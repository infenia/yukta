// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator.tracker;

import com.infenia.yukta.event.BreakpointEvent;
import com.infenia.yukta.event.ControlStateEvent;
import com.infenia.yukta.event.NodeControlStateEvent;
import com.infenia.yukta.event.TaskStatusEvent;
import com.infenia.yukta.event.TrackerEvent;
import com.infenia.yukta.event.WorkflowLogEvent;
import com.infenia.yukta.event.WorkflowStatusEvent;
import com.infenia.yukta.logging.api.PluginLogEntry;
import com.infenia.yukta.model.execution.NodeControlState;
import com.infenia.yukta.model.execution.RunControlState;
import com.infenia.yukta.model.execution.TaskProgress;
import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.model.execution.WorkflowProgress;
import com.infenia.yukta.model.workflow.WorkflowKey;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.core.LogLevel;
import com.infenia.yukta.service.log.ExecutionLogStore;
import com.infenia.yukta.service.redact.SecretScrubber;
import com.infenia.yukta.service.review.EngineLatency;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import com.infenia.yukta.service.streaming.StatusHistoryCache;
import com.infenia.yukta.validation.NodeId;
import com.infenia.yukta.validation.SessionId;
import com.infenia.yukta.validation.WorkflowId;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.util.concurrent.Queues;

/** Service for tracking the progress of workflows and tasks. */
@Slf4j
@Service
@Validated
@EnableConfigurationProperties(TrackerProperties.class)
@SuppressWarnings({
  "PMD.GodClass",
  "PMD.CyclomaticComplexity",
  "PMD.ExcessiveImports",
  "PMD.TooManyMethods",
  "PMD.CouplingBetweenObjects",
  "PMD.AvoidDuplicateLiterals"
})
public class DefaultTaskTrackerService implements TaskTrackerService {

  /** Batch size for event processing. */
  private static final int BATCH_SIZE = 100;

  /** How far up a tree of runs {@link #isWithin} looks (sub-workflows nest at most 5 deep). */
  private static final int MAX_TREE_DEPTH = 16;

  /** Finished executions kept per session for history; older ones are dropped on cleanup. */
  /* default */ static final int MAX_FINISHED_PER_SESSION =
      ExecutionHistory.MAX_FINISHED_PER_SESSION;

  /** Most log events that may wait to be applied before further ones are dropped. */
  private static final int MAX_PENDING_LOGS = 10_000;

  /** Metric counting events the tracker could not queue. */
  private static final String DROPPED_METRIC = "yukta.tracker.dropped";

  /** Time to live for execution data after terminal status. */
  private final Duration cleanupTtl;

  /** Metrics and observations of runs and nodes. */
  private final RunTelemetry telemetry;

  /** Takes the engine timings to the run analytics. */
  private final ExecutionEventFeed eventFeed;

  /** Map of session ID to workflow states. */
  private final Map<String, Map<String, WorkflowState>> sessionStates = new ConcurrentHashMap<>();

  /** When each session last started or ended a run, to pick the one to evict. */
  private final Map<String, Long> sessionUsed = new ConcurrentHashMap<>();

  /** Clock for {@link #sessionUsed}, in nanoseconds; replaced in tests. */
  private LongSupplier clock = System::nanoTime;

  /**
   * How long a session with no run going is kept after its last run started or ended; unset keeps
   * every session ({@code yukta.tracker.session-ttl}, for example {@code 24h}).
   */
  private final @Nullable Duration sessionTtl;

  /** Periodically drops the sessions that have been idle past {@link #sessionTtl}. */
  private @Nullable Disposable sessionSweeper;

  /** Most sessions kept in memory; 0 keeps them all. Evicted history is served from the log. */
  private final int maxSessions;

  /** Map of execution ID to workflow state. */
  private final Map<String, WorkflowState> executionIndex = new ConcurrentHashMap<>();

  /** Map of workflow ID to latest execution ID. */
  private final Map<WorkflowKey, String> latestExecs = new ConcurrentHashMap<>();

  /** Map of workflow ID to status sinks. */
  private final Map<String, Sinks.Many<WorkflowProgress>> statusSinks = new ConcurrentHashMap<>();

  /**
   * Queue of every tracker event. A single ordered queue guarantees that a node's last status is
   * applied before the workflow's terminal status, and that log lines keep their place. Offering
   * never fails or spins, so no producer can lose an event to contention.
   */
  private final Queue<TrackerEvent> events = Queues.<TrackerEvent>unboundedMultiproducer().get();

  /** Drain requests not yet served; the drain runs only while this is above zero. */
  private final AtomicInteger drainsMissed = new AtomicInteger();

  /** The one thread that applies events; a failing batch is logged and the drain goes on. */
  private final Scheduler drainer = Schedulers.newSingle("yukta-tracker", true);

  /** Set by {@link #init()}; events queued before it wait for it. */
  private final AtomicBoolean draining = new AtomicBoolean();

  /** Log events accepted but not yet consumed; bounds how much a chatty plugin can queue. */
  private final AtomicInteger pendingLogs = new AtomicInteger();

  /** Live log and status streams of the executions. */
  private final ExecutionStreams streams;

  /** Finished executions remembered for each session. */
  private final ExecutionHistory history;

  /** Masks resolved secrets in log lines; null when not wired. */
  private SecretScrubber scrubber;

  /** Whether this server leads; a server without an election always does. */
  private final java.util.concurrent.atomic.AtomicReference<java.util.function.BooleanSupplier>
      leadership = new java.util.concurrent.atomic.AtomicReference<>(() -> true);

  /** Applies queued events to the execution states. */
  private final TrackerEventApplier applier;

  /** Finished runs waiting for their cleanup, and the sweep that runs them. */
  private final ExecutionCleanups cleanups;

  /**
   * Create the tracker from the {@code yukta.tracker} settings.
   *
   * @param settings the settings: cleanup TTL, session TTL and most sessions kept
   * @param statusHistoryCache the cache for storing recent workflow progress updates
   * @param executionLog durable log of run starts and ends
   * @param meters registry for the node metrics
   * @param observations registry for the node observations; each node run is one observation named
   *     {@code yukta.node}
   * @param eventFeed receives what happens to every execution
   */
  public DefaultTaskTrackerService(
      final TrackerProperties settings,
      final StatusHistoryCache statusHistoryCache,
      final ExecutionLogStore executionLog,
      final MeterRegistry meters,
      final ObservationRegistry observations,
      final ExecutionEventFeed eventFeed) {
    this.cleanupTtl = settings.cleanupTtl();
    this.cleanups = new ExecutionCleanups(cleanupTtl);
    this.sessionTtl = settings.sessionTtl();
    this.maxSessions = settings.maxSessions();

    this.telemetry = new RunTelemetry(meters, observations);
    this.eventFeed = eventFeed;
    Gauge.builder("yukta.tracker.queue.depth", events, Queue::size)
        .description("Tracker events accepted but not yet applied")
        .register(meters);
    this.streams =
        new ExecutionStreams(
            statusSinks,
            statusHistoryCache,
            this::findState,
            DefaultTaskTrackerService::toProgress);
    this.history = new ExecutionHistory(sessionStates, executionIndex);
    this.applier =
        new TrackerEventApplier(
            this::findState,
            telemetry,
            executionLog,
            eventFeed,
            streams,
            pendingLogs,
            this::scheduleCleanup,
            () -> leadership.get().getAsBoolean());
  }

  /**
   * Lets a server that lost the leader lease skip the run-end events of its stopped runs.
   *
   * @param election the election
   */
  @Autowired(required = false)
  public void setLeaderElection(final com.infenia.yukta.service.leader.LeaderElection election) {
    leadership.set(election::isLeader);
  }

  /**
   * Masks resolved secrets in every log line and node status.
   *
   * @param secretScrubber the scrubber
   */
  @Autowired(required = false)
  public void setSecretScrubber(final SecretScrubber secretScrubber) {
    this.scrubber = secretScrubber;
  }

  /** Replace the clock of the session times (nanoseconds); call before {@link #init()}. */
  /* default */ void useClock(final LongSupplier sessionClock) {
    this.clock = sessionClock;
  }

  /** Initialize background event consumers. */
  @PostConstruct
  public void init() {
    log.atInfo()
        .addKeyValue("cleanupTtl", cleanupTtl)
        .addKeyValue("batchSize", BATCH_SIZE)
        .log("Initialized DefaultTaskTrackerService with event consumers");
    draining.set(true);
    requestDrain();
    cleanups.startSweeper(() -> cleanups.drainDue(clock.getAsLong(), this::cleanupExecution));
    startSessionSweeper();
  }

  private void startSessionSweeper() {
    final Duration ttl = sessionTtl;
    if (sweepOff(ttl)) {
      return;
    }
    // often enough that a session leaves soon after its time is up, rarely enough to cost nothing
    final Duration period =
        Duration.ofMillis(Math.clamp(ttl.dividedBy(4).toMillis(), 1_000L, 60_000L));
    sessionSweeper =
        Flux.interval(period, Schedulers.parallel())
            .concatMap(_ ->
                Mono.fromRunnable(this::evictExpiredSessions)
                    .onErrorResume(e -> {
                      log.atError()
                          .setCause(e)
                          .log("Dropping idle tracker sessions failed; will try again");
                      return Mono.empty();
                    }))
            .subscribe();
    log.atInfo()
        .addKeyValue("sessionTtl", ttl)
        .addKeyValue("sweepEvery", period)
        .log("Dropping tracker sessions that have been idle past the session TTL");
  }

  /** Stops the sweep of idle sessions. */
  @PreDestroy
  public void stopSessionSweeper() {
    Optional.ofNullable(sessionSweeper).ifPresent(Disposable::dispose);
    cleanups.stop();
    drainer.dispose();
  }

  /**
   * Start tracking a new workflow execution for a session.
   *
   * @param executionId the unique execution identifier
   * @param sessionId the session identifier
   * @param workflowId the workflow identifier
   * @param nodeIds the list of node IDs in the workflow DAG
   * @return a Mono that completes when the workflow tracking is started
   */
  @Override
  public Mono<Void> startWorkflow(
      @NotBlank final String executionId,
      @SessionId final String sessionId,
      @WorkflowId final String workflowId,
      @NotEmpty final List<String> nodeIds) {
    return Mono.fromRunnable(() -> {
      final WorkflowState state =
          new WorkflowState(
              executionId, sessionId, workflowId, RunStatus.RUNNING, nodeIds, Instant.now());

      // one atomic step, so that evicting the session cannot remove the map between lookup and
      // put
      sessionStates.compute(
          sessionId,
          (_, runs) -> {
            final Map<String, WorkflowState> map =
                Objects.requireNonNullElseGet(runs, ConcurrentHashMap::new);
            map.put(executionId, state);
            return map;
          });

      executionIndex.put(executionId, state);
      sessionUsed.put(sessionId, clock.getAsLong());
      evictOldSessions(sessionId);
      state.traceId = telemetry.runStarted(executionId, sessionId, workflowId);

      latestExecs.put(getLatestKey(sessionId, workflowId), executionId);

      streams.open(executionId);

      log.atInfo()
          .addKeyValue("executionId", executionId)
          .addKeyValue("sessionId", sessionId)
          .addKeyValue("workflowId", workflowId)
          .addKeyValue("nodeCount", nodeIds.size())
          .log("Started tracking workflow execution");
    });
  }

  /**
   * Update the status of a specific node.
   *
   * @param executionId the execution identifier
   * @param nodeId the ID of the node
   * @param module the module name
   * @param status the new status
   * @return a Mono that completes when the task status is updated
   */
  @Override
  public Mono<Void> updateTaskStatus(
      @NotBlank final String executionId,
      @NodeId final String nodeId,
      @NotBlank @Size(max = 256) final String module,
      @NotNull final RunStatus status) {
    return updateTaskStatus(executionId, nodeId, module, status, Map.of());
  }

  /**
   * Update the status and metadata of a specific node.
   *
   * @param executionId the execution identifier
   * @param nodeId the ID of the node
   * @param module the module name
   * @param status the new status
   * @param metadata the task metadata
   * @return a Mono that completes when the task status is updated
   */
  @Override
  public Mono<Void> updateTaskStatus(
      @NotBlank final String executionId,
      @NodeId final String nodeId,
      @NotBlank @Size(max = 256) final String module,
      @NotNull final RunStatus status,
      @NotNull final Map<String, Object> metadata) {
    return Mono.fromRunnable(
        () -> emitTaskStatusEvent(executionId, nodeId, module, status, metadata));
  }

  /**
   * Emit a task status event for asynchronous processing.
   *
   * @param executionId the execution identifier
   * @param nodeId the node identifier
   * @param module the module name
   * @param status the new status
   * @param metadata the task metadata
   */
  @Override
  public void emitTaskStatusEvent(
      @NotBlank final String executionId,
      @NotBlank final String nodeId,
      @NotBlank @Size(max = 256) final String module,
      @NotNull final RunStatus status,
      @NotNull final Map<String, Object> metadata) {
    log.atDebug()
        .addKeyValue("executionId", executionId)
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("module", module)
        .addKeyValue("status", status)
        .addKeyValue("metadataSize", metadata.size())
        .log("Emitting task status event");
    // a node's error text can quote a secret it was given
    final Map<String, Object> safe = scrubber == null ? metadata : scrubber.scrubMap(metadata);
    publish(TaskStatusEvent.create(executionId, nodeId, module, status, safe));
  }

  @Override
  public void recordDefinitionVersion(
      @NotBlank final String executionId, @NotBlank final String version) {
    final WorkflowState state = findState(executionId);
    if (state != null) {
      state.definitionVersion = version;
    }
  }

  @Override
  public void recordLineage(
      @NotBlank final String executionId,
      @Nullable final String parentExecutionId,
      @Nullable final String restartOf) {
    final WorkflowState state = findState(executionId);
    if (state != null) {
      final WorkflowState parent =
          Optional.ofNullable(parentExecutionId).map(this::findState).orElse(null);
      state.parentExecutionId = parentExecutionId;
      state.restartOf = restartOf;
      state.rootExecutionId =
          parentExecutionId == null
              ? executionId
              : Optional.ofNullable(parent).map(p -> p.rootExecutionId).orElse(parentExecutionId);
    }
  }

  @Override
  public boolean isWithin(@NotBlank final String executionId, @NotBlank final String ancestorId) {
    String current = executionId;
    // a run nests at most a few levels deep; the bound also ends a broken (cyclic) record
    for (int level = 0; current != null && level <= MAX_TREE_DEPTH; level++) {
      if (current.equals(ancestorId)) {
        return true;
      }
      current =
          Optional.ofNullable(findState(current))
              .map(state -> state.parentExecutionId)
              .orElse(null);
    }
    return false;
  }

  @Override
  public Lineage lineage(@NotBlank final String executionId) {
    // bounded like isWithin, so a broken (cyclic) record ends
    final List<String> chain =
        Stream.iterate(executionId, Objects::nonNull, this::parentOf)
            .limit(MAX_TREE_DEPTH + 1L)
            .toList();
    return new Lineage(chain.getLast(), chain.size() - 1);
  }

  private @Nullable String parentOf(final String executionId) {
    return Optional.ofNullable(findState(executionId))
        .map(state -> state.parentExecutionId)
        .orElse(null);
  }

  @Override
  public List<WorkflowExecutionSummary> getTree(@NotBlank final String rootExecutionId) {
    return executionIndex.values().stream()
        // every run records its root, so only a root that is not the recorded one needs the walk
        .filter(state ->
            rootExecutionId.equals(state.rootExecutionId)
                || rootExecutionId.equals(state.executionId)
                || isWithin(state.executionId, rootExecutionId))
        .map(ExecutionHistory::summary)
        .sorted(Comparator.comparing(WorkflowExecutionSummary::startTime))
        .toList();
  }

  /**
   * Record an operator control state for an execution and notify status subscribers.
   *
   * @param executionId the execution identifier
   * @param state the new control state
   */
  @Override
  public void emitControlStateEvent(
      @NotBlank final String executionId, @NotNull final RunControlState state) {
    // queued like every other change, so the applier is the only writer of the state and snapshots
    publish(new ControlStateEvent(executionId, state));
  }

  @Override
  public void emitNodeControlStateEvent(
      @NotBlank final String executionId,
      @NotBlank final String nodeId,
      @NotNull final NodeControlState state) {
    publish(new NodeControlStateEvent(executionId, nodeId, state));
  }

  @Override
  public void emitBreakpointEvent(
      @NotBlank final String executionId,
      @NotBlank final String nodeId,
      final TaskProgress.@Nullable Breakpoint breakpoint) {
    publish(new BreakpointEvent(executionId, nodeId, breakpoint));
  }

  @Override
  public void recordRetry(final String module) {
    telemetry.retried(module);
  }

  @Override
  public void recordPluginStart(final String executionId) {
    final Duration took = telemetry.pluginStarted(executionId);
    if (took != null) {
      publishLatency(executionId, EngineLatency.Stage.START, took);
    }
  }

  @Override
  public void recordHandoff(final String executionId, final Duration latency) {
    telemetry.handedOff(latency);
    // ponytail: one feed event per message; sample here if a hot workflow makes this a cost
    publishLatency(executionId, EngineLatency.Stage.HANDOFF, latency);
  }

  @Override
  public io.micrometer.observation.@Nullable Observation observation(
      final String executionId, final String nodeId) {
    return telemetry.observation(executionId, nodeId);
  }

  private void publishLatency(
      final String executionId, final EngineLatency.Stage stage, final Duration took) {
    final WorkflowState state = findState(executionId);
    if (state != null) {
      eventFeed.publishLatency(
          new EngineLatency(
              executionId, state.sessionId, state.workflowId, stage, took.toNanos() / 1e6));
    }
  }

  @Override
  public void recordEdgeDropped(final String module, final String nodeId) {
    telemetry.edgeDropped(module);
  }

  /**
   * Emit a workflow status event for asynchronous processing.
   *
   * @param executionId the execution identifier
   * @param status the final status
   */
  @Override
  public void emitWorkflowStatusEvent(
      @NotBlank final String executionId, @NotNull final RunStatus status) {
    log.atDebug()
        .addKeyValue("executionId", executionId)
        .addKeyValue("status", status)
        .log("Emitting workflow status event");
    publish(WorkflowStatusEvent.create(executionId, status));
  }

  /**
   * Emit a log event for asynchronous processing.
   *
   * @param executionId the execution identifier
   * @param nodeId the node identifier (for plugin resolution)
   * @param line the log line
   */
  @Override
  public void emitLogEvent(
      @NotBlank final String executionId,
      @NotBlank final String nodeId,
      @NotBlank @Size(max = 16_384) final String line) {
    emitLogEvent(executionId, nodeId, line, false);
  }

  /**
   * Emit a log event, remembering which stream the line came from.
   *
   * @param executionId the execution identifier
   * @param nodeId the node identifier (for plugin resolution)
   * @param line the log line
   * @param stderr true if the line came from the plugin's error stream
   */
  @Override
  public void emitLogEvent(
      @NotBlank final String executionId,
      @NotBlank final String nodeId,
      @NotBlank @Size(max = 16_384) final String line,
      final boolean stderr) {
    emitLogEvent(executionId, nodeId, line, stderr, null);
  }

  /**
   * Emit a log event with the level its plugin gave it. Every producer routes through here, so a
   * text of several lines is split into one event per line and each line is rated on its own.
   *
   * @param executionId the execution identifier
   * @param nodeId the node identifier (for plugin resolution)
   * @param line the log line
   * @param stderr true if the line came from the plugin's error stream
   * @param level the level, or {@code null} to have the tracker rate the line
   */
  @Override
  public void emitLogEvent(
      @NotBlank final String executionId,
      @NotBlank final String nodeId,
      @NotBlank @Size(max = 16_384) final String line,
      final boolean stderr,
      @Nullable final LogLevel level) {
    log.atTrace()
        .addKeyValue("executionId", executionId)
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("lineLength", line.length())
        .log("Emitting workflow log event");
    final String safe = scrubber == null ? line : scrubber.scrub(line);
    for (final String piece : safe.split("\\R")) {
      if (!piece.isBlank()) {
        emitSingleLine(executionId, nodeId, piece, stderr, level);
      }
    }
  }

  private void emitSingleLine(
      final String executionId,
      final String nodeId,
      final String line,
      final boolean stderr,
      @Nullable final LogLevel level) {
    // Log lines are best effort: when too many are waiting they are dropped and counted, so they
    // can never delay or displace a state change.
    if (pendingLogs.incrementAndGet() > MAX_PENDING_LOGS) {
      pendingLogs.decrementAndGet();
      telemetry.dropped(DROPPED_METRIC, "log");
      return;
    }
    if (!publish(WorkflowLogEvent.create(executionId, nodeId, line, stderr, level))) {
      pendingLogs.decrementAndGet();
    }
  }

  /**
   * Queues a state or log event and makes sure a drain runs; this only fails once shut down.
   *
   * @return whether the event was queued
   */
  private boolean publish(final TrackerEvent event) {
    if (drainer.isDisposed()) {
      telemetry.dropped(DROPPED_METRIC, event instanceof WorkflowLogEvent ? "log" : "state");
      log.atError()
          .addKeyValue("event", event.getClass().getSimpleName())
          .log("Tracker event lost: the tracker is shut down");
      return false;
    }
    events.offer(event);
    if (draining.get()) {
      requestDrain();
    }
    return true;
  }

  private void requestDrain() {
    if (drainsMissed.getAndIncrement() == 0) {
      try {
        drainer.schedule(this::drain);
      } catch (final RejectedExecutionException closed) {
        drainsMissed.set(0);
      }
    }
  }

  /** Applies queued events in batches until the queue stays empty; one drain runs at a time. */
  private void drain() {
    final List<TrackerEvent> batch = new ArrayList<>(BATCH_SIZE);
    int missed = 1;
    do {
      for (TrackerEvent event = events.poll(); event != null; event = events.poll()) {
        batch.add(event);
        if (batch.size() == BATCH_SIZE) {
          applySafely(batch);
        }
      }
      applySafely(batch);
      missed = drainsMissed.addAndGet(-missed);
    } while (missed != 0);
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // a failure is logged, never fatal
  private void applySafely(final List<TrackerEvent> batch) {
    if (batch.isEmpty()) {
      return;
    }
    try {
      handleEvents(List.copyOf(batch));
    } catch (final RuntimeException e) {
      log.atError()
          .setCause(e)
          .addKeyValue("batchSize", batch.size())
          .log("Error processing tracker event batch");
    }
    batch.clear();
  }

  /**
   * Finish the workflow execution.
   *
   * @param executionId the execution identifier
   * @param status the final status
   * @return a Mono that completes when the workflow is finished
   */
  @Override
  public Mono<Void> finishWorkflow(
      @NotBlank final String executionId, @NotNull final RunStatus status) {
    return Mono.fromRunnable(() -> {
      log.atInfo()
          .addKeyValue("executionId", executionId)
          .addKeyValue("status", status)
          .log("Finishing workflow execution");
      emitWorkflowStatusEvent(executionId, status);
    });
  }

  /**
   * Append a log line to the live output.
   *
   * @param executionId the execution identifier
   * @param line the log line
   * @return a Mono that completes when the log line is appended
   */
  @Override
  public Mono<Void> appendLog(
      @NotBlank final String executionId, @NotBlank @Size(max = 16_384) final String line) {
    return Mono.fromRunnable(() -> emitLogEvent(executionId, "system", line));
  }

  /**
   * Get the current progress of a workflow execution.
   *
   * @param sessionId the session identifier
   * @param executionId the execution identifier
   * @return the workflow progress
   */
  @Override
  public WorkflowProgress getProgress(
      @SessionId final String sessionId, @NotBlank final String executionId) {
    return Optional.ofNullable(sessionStates.get(sessionId))
        .map(states -> states.get(executionId))
        .map(DefaultTaskTrackerService::toProgress)
        .orElse(null);
  }

  private static WorkflowProgress toProgress(final WorkflowState state) {
    return new WorkflowProgress(
        state.executionId,
        state.sessionId,
        state.workflowId,
        state.status,
        state.getTasks(),
        state.startTime,
        state.endTime,
        state.controlState,
        state.definitionVersion,
        state.parentExecutionId,
        state.rootExecutionId,
        state.restartOf,
        state.traceId);
  }

  /**
   * Get workflow progress by execution ID only (independent of session).
   *
   * <p>Used internally when only the execution ID is known, without session context.
   *
   * @param executionId the execution identifier
   * @return the workflow progress, or null if not found
   */
  @Override
  public WorkflowProgress getProgressByExecutionId(@NotBlank final String executionId) {
    return Optional.ofNullable(executionIndex.get(executionId))
        .map(DefaultTaskTrackerService::toProgress)
        .orElse(null);
  }

  /**
   * Get the latest execution ID for a workflow in a session.
   *
   * @param sessionId the session identifier
   * @param workflowId the workflow identifier
   * @return the execution identifier or null if none
   */
  @Override
  public String getLatestExecutionId(
      @SessionId final String sessionId, @WorkflowId final String workflowId) {
    return latestExecs.get(getLatestKey(sessionId, workflowId));
  }

  /**
   * Get the log stream for an execution with history and auto-termination.
   *
   * <p>Emits all logs from execution start, then continues with live logs as they arrive. Stream
   * auto-completes when execution reaches terminal state.
   *
   * @param executionId the execution identifier
   * @return the log flux that completes on workflow terminal state
   */
  @Override
  public Flux<String> getLogStream(@NotBlank final String executionId) {
    return streams.logStream(executionId);
  }

  /**
   * Get a Flux of all log entries across all executions.
   *
   * <p>Converts WorkflowLogEvent to PluginLogEntry with available context. Missing fields
   * (pluginId, pluginName, stream, logLevel) are populated with defaults or derived values.
   *
   * @return flux of plugin log entries
   */
  @Override
  public Flux<PluginLogEntry> getLogFlux() {
    return streams.logFlux();
  }

  /**
   * Puts a run that ended before this server started back into history, with who started it.
   *
   * @param executionId the execution identifier
   * @param sessionId the session identifier
   * @param workflowId the workflow identifier
   * @param status final workflow status
   * @param nodeStatuses final status of each node
   * @param started when it started
   * @param ended when it ended
   * @param definitionVersion content hash of the graph the run used, or null if not recorded
   * @param initiator who or what started the run, or null if not recorded
   */
  @Override
  @SuppressWarnings("PMD.UseObjectForClearerAPI")
  public void restore(
      final String executionId,
      final String sessionId,
      final String workflowId,
      final RunStatus status,
      final Map<String, RunStatus> nodeStatuses,
      final Instant started,
      final Instant ended,
      final String definitionVersion,
      final String initiator) {
    history.restore(
        executionId,
        sessionId,
        workflowId,
        status,
        nodeStatuses,
        started,
        ended,
        definitionVersion,
        initiator);
  }

  @Override
  public void setInitiator(final String executionId, final String initiator) {
    Optional.ofNullable(executionIndex.get(executionId)).ifPresent(s -> s.initiator = initiator);
  }

  /**
   * Get history of executions for a session.
   *
   * @param sessionId the session identifier
   * @return Mono containing list of workflow execution summaries
   */
  @Override
  public Mono<List<WorkflowExecutionSummary>> getHistory(@SessionId final String sessionId) {
    return Mono.fromCallable(() -> history.summaries(sessionId, _ -> true));
  }

  /**
   * Get history of executions for a single workflow within a session.
   *
   * @param sessionId the session identifier
   * @param workflowId the workflow identifier
   * @return Mono containing list of workflow execution summaries for the given workflow
   */
  @Override
  public Mono<List<WorkflowExecutionSummary>> getHistory(
      @SessionId final String sessionId, @WorkflowId final String workflowId) {
    return Mono.fromCallable(
        () -> history.summaries(sessionId, state -> workflowId.equals(state.workflowId)));
  }

  /**
   * List all active sessions being tracked.
   *
   * @return list of session IDs
   */
  @Override
  public List<String> getActiveSessions() {
    return List.copyOf(sessionStates.keySet());
  }

  /**
   * Remove tracking data for a session.
   *
   * @param sessionId the session identifier
   */
  @Override
  public void removeSession(@SessionId final String sessionId) {
    sessionUsed.remove(sessionId);
    history.forget(sessionId);
    dropSession(sessionId, sessionStates.remove(sessionId));
  }

  private void dropSession(final String sessionId, final Map<String, WorkflowState> states) {
    if (states != null) {
      final int executionCount = states.size();
      states
          .keySet()
          .forEach(execId -> {
            executionIndex.remove(execId);
            streams.drop(execId);
          });
      // by run, not by session: a run started again under this id since keeps its entry
      latestExecs.values().removeIf(states::containsKey);
      log.atInfo()
          .addKeyValue("sessionId", sessionId)
          .addKeyValue("executionsRemoved", executionCount)
          .log("Removed tracking data for session");
    } else {
      log.atDebug().addKeyValue("sessionId", sessionId).log("Session not found for removal");
    }
  }

  /**
   * Drops the session that started a run longest ago while there are more than {@code maxSessions},
   * never one with a run still going and never the session that just started.
   *
   * <p>Each pass scans every session and its runs, so a start costs O(sessions) while the limit is
   * exceeded; that is cheap for a small {@code maxSessions}, the intended use.
   */
  private void evictOldSessions(final String current) {
    while (maxSessions > 0 && sessionStates.size() > maxSessions) {
      final String oldest =
          sessionStates.entrySet().stream()
              .filter(e -> !e.getKey().equals(current))
              .filter(
                  e -> e.getValue().values().stream().allMatch(state -> state.status.isTerminal()))
              .map(Map.Entry::getKey)
              .min(Comparator.comparingLong(id -> sessionUsed.getOrDefault(id, 0L)))
              .orElse(null);
      if (oldest == null) {
        return;
      }
      removeSessionIfIdle(oldest);
    }
  }

  /**
   * Removes a session only if none of its runs is going; the check and the removal are one step.
   */
  private void removeSessionIfIdle(final String sessionId) {
    final Map<String, Map<String, WorkflowState>> removed = new ConcurrentHashMap<>();
    sessionStates.computeIfPresent(
        sessionId,
        (_, runs) -> {
          if (runs.values().stream().allMatch(state -> state.status.isTerminal())) {
            removed.put(sessionId, runs);
            return null;
          }
          return runs;
        });
    if (removed.containsKey(sessionId)) {
      sessionUsed.remove(sessionId);
      history.forget(sessionId);
      dropSession(sessionId, removed.get(sessionId));
    }
  }

  /**
   * Drops every session that has no run going and has been idle longer than {@code
   * yukta.tracker.session-ttl}; does nothing when that is not set. A session is idle from the end
   * of its last run, or from its last start if that is newer.
   */
  /* default */ void evictExpiredSessions() {
    final Duration ttl = sessionTtl;
    if (sweepOff(ttl)) {
      return;
    }
    final long now = clock.getAsLong();
    final long ttlNanos = ttl.toNanos();
    // removeSessionIfIdle makes the check that a session has no run going, atomically with removal
    sessionStates.keySet().stream()
        // a session nobody has touched since startup counts as used now, so it gets a full TTL
        .filter(id -> now - sessionUsed.computeIfAbsent(id, _ -> now) > ttlNanos)
        .toList()
        .forEach(this::removeSessionIfIdle);
  }

  /** Applies a batch of events strictly in the order in which they were emitted. */
  /* default */ void handleEvents(final List<TrackerEvent> events) {
    applier.apply(events);
  }

  /**
   * Get the status stream for an execution.
   *
   * @param executionId the execution identifier
   * @return the status flux
   */
  @Override
  public Flux<WorkflowProgress> getStatusStream(@NotBlank final String executionId) {
    return getStatusStream(executionId, true);
  }

  /**
   * Get a flux of status updates for an execution with optional history.
   *
   * <p>If includeHistory is true, emits cached historical updates first, then chains to live
   * updates. Stream auto-completes when a terminal state is detected. Each live update is cached
   * for future clients.
   *
   * @param executionId the execution identifier
   * @param includeHistory if true, emit cached history before live updates
   * @return the status flux (history + live), or empty if execution not found
   */
  @Override
  public Flux<WorkflowProgress> getStatusStream(
      @NotBlank final String executionId, final boolean includeHistory) {
    return streams.statusStream(executionId, includeHistory);
  }

  /** Whether the idle sweep is off: no session TTL is set, or it is not positive. */
  private static boolean sweepOff(@Nullable final Duration ttl) {
    return ttl == null || ttl.compareTo(Duration.ZERO) <= 0;
  }

  private WorkflowState findState(final String executionId) {
    return executionIndex.get(executionId);
  }

  private WorkflowKey getLatestKey(final String sessionId, final String workflowId) {
    return new WorkflowKey(sessionId, workflowId);
  }

  private void scheduleCleanup(final String executionId) {
    Optional.ofNullable(executionIndex.get(executionId))
        .ifPresent(ended -> sessionUsed.put(ended.sessionId, clock.getAsLong()));
    log.atDebug()
        .addKeyValue("executionId", executionId)
        .addKeyValue("delayMs", cleanupTtl.toMillis())
        .log("Scheduled execution cleanup");
    cleanups.schedule(executionId, clock.getAsLong());
  }

  private void cleanupExecution(final String executionId) {
    log.atDebug().addKeyValue("executionId", executionId).log("Cleaning up execution data");
    streams.close(executionId);
    applier.forget(executionId);
    // the run stays findable by id until the per-session cap pushes it out of history
    final WorkflowState state = executionIndex.get(executionId);
    if (state != null) {
      history.trim(state);
    }
    log.atDebug().addKeyValue("executionId", executionId).log("Completed execution cleanup");
  }
}
