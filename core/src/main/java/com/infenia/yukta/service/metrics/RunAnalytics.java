// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.metrics;

import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.service.log.ExecutionLogEvent;
import com.infenia.yukta.service.log.ExecutionLogStore;
import com.infenia.yukta.service.review.EngineLatency;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import io.micrometer.core.instrument.Metrics;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.BufferOverflowStrategy;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * Per-minute aggregates of what happened to the runs, per session and per workflow, built from the
 * execution event feed.
 *
 * <p>Micrometer carries no session or workflow tag, because that would multiply the series. This
 * class keeps the same facts bounded instead: 24 hours of minute buckets for the whole server and
 * for at most {@value #MAX_SCOPES} sessions and {@value #MAX_SCOPES} workflows (the rest are folded
 * into {@code session:other} and {@code workflow:other}), with at most {@value #SAMPLES} duration
 * samples per bucket. History is lost on restart.
 *
 * <p>A scope is {@code global}, {@code session:<id>} or {@code workflow:<id>}; an unknown scope
 * answers with nothing.
 */
@Slf4j
@Component
// All state is guarded by this one lock, so plain maps and method-level synchronization are right.
@SuppressWarnings({
  "PMD.TooManyMethods",
  "PMD.ExcessiveImports",
  "PMD.UseConcurrentHashMap",
  "PMD.AvoidSynchronizedAtMethodLevel",
  "PMD.AvoidInstantiatingObjectsInLoops",
  "PMD.GodClass",
  "PMD.CyclomaticComplexity",
  "PMD.CouplingBetweenObjects"
})
public class RunAnalytics {

  /** The scope of the whole server. */
  public static final String GLOBAL = "global";

  private static final String WORKFLOW_SCOPE = "workflow:";

  /** Most sessions, and most workflows, tracked on their own. */
  private static final int MAX_SCOPES = 50;

  /**
   * Duration samples kept per bucket; later runs of the same minute are counted but not sampled.
   */
  private static final int SAMPLES = 64;

  /** A command as {@code ControlAudit} logs it: the name, and who sent it if known. */
  private static final Pattern LOGGED_COMMAND = Pattern.compile("(.*?)(?: \\[by (.*)])?");

  /** Failed run ids kept per bucket. */
  private static final int FAILED_IDS = 20;

  /** Most control annotations kept. */
  private static final int MAX_ANNOTATIONS = 500;

  /** Most runs followed at once. */
  private static final int MAX_LIVE = 10_000;

  /** Milliseconds in a minute. */
  private static final long MINUTE = 60_000L;

  /** How long buckets are kept. */
  private static final Duration RETENTION = Duration.ofHours(24);

  /**
   * What the seed reads, only within {@link #RETENTION}: starts first, so each end finds its start
   * (a run that started before the window counts without a duration).
   */
  private static final List<ExecutionLogEvent.Type> SEEDED_TYPES =
      List.of(
          ExecutionLogEvent.Type.RUN_STARTED,
          ExecutionLogEvent.Type.RUN_FINISHED,
          ExecutionLogEvent.Type.RUN_ABORTED,
          ExecutionLogEvent.Type.CONTROL_APPLIED,
          ExecutionLogEvent.Type.CONTROL_REJECTED);

  /** Statuses that count as a failure. */
  private static final Set<String> FAILED =
      Set.of(RunStatus.FAILED.name(), RunStatus.TIMED_OUT.name());

  /**
   * Distinct nodes kept per minute (in the server bucket only); later ones that minute are left
   * out.
   */
  private static final int MAX_NODE_KEYS = 50;

  /** Duration samples kept per node and minute. */
  private static final int NODE_SAMPLES = 16;

  /** The kind of scope for session and workflow keys. */
  private static final String OTHER = "other";

  /** Where the events come from. */
  private final ExecutionEventFeed feed;

  /** The durable log the aggregates are seeded from at start, or null. */
  private final @Nullable ExecutionLogStore logStore;

  /** The time of "now" for elapsed times. */
  private final Clock clock;

  /** Minute buckets by scope. */
  private final Map<String, NavigableMap<Long, Bucket>> scopes = new HashMap<>();

  /** Runs that have not ended; access-ordered, so the one idle longest is evicted first. */
  private final Map<String, RunState> live =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, RunState> eldest) {
          return size() > MAX_LIVE;
        }
      };

  /**
   * Runs the feed ended before the seed from the log ran, so the seed does not count a run twice
   * that ended between the subscription and the read of the log. Emptied once seeded.
   */
  private final Set<String> countedLive = new HashSet<>();

  /** Whether the seed has run (nothing to seed from counts as done). */
  private boolean seeded;

  /** Control commands, newest last. */
  private final List<Annotation> controlLog = new ArrayList<>();

  /** The subscription to the feed. */
  private Disposable subscription;

  /** The subscription to the engine timings. */
  private Disposable latencySubscription;

  /** The thread updates run on; its own, so a busy dashboard cannot hold up shared timers. */
  private final Scheduler analytics = Schedulers.newSingle("yukta-analytics", true);

  /**
   * Creates the aggregator, seeded at start from the execution log when there is one.
   *
   * @param feed the event feed
   * @param logStore the execution log, if any
   */
  @Autowired
  public RunAnalytics(
      final ExecutionEventFeed feed, final ObjectProvider<ExecutionLogStore> logStore) {
    this(feed, Clock.systemUTC(), logStore.getIfAvailable());
  }

  /* default */ RunAnalytics(
      final ExecutionEventFeed feed, final Clock clock, final @Nullable ExecutionLogStore store) {
    this.feed = feed;
    this.clock = clock;
    this.logStore = store;
    this.seeded = store == null;
  }

  /** Counts an event the analytics buffer had no room for. */
  /* default */ static void countDropped() {
    Metrics.counter("yukta.tracker.dropped", "kind", "analytics").increment();
  }

  /**
   * Runs one update; a failure is logged and counted, so one bad event cannot end the feed.
   *
   * @param update the update
   * @param kind what was being taken in, for the log and the meter
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // a failure is logged, never fatal
  /* default */ static void safely(final Runnable update, final String kind) {
    try {
      update.run();
    } catch (final RuntimeException e) {
      Metrics.counter("yukta.analytics.failed", "kind", kind).increment();
      log.atWarn().setCause(e).addKeyValue("kind", kind).log("Run analytics skipped an update");
    }
  }

  /** Starts following the feed. */
  @PostConstruct
  /* default */ void start() {
    // own thread and buffer: a dashboard query holding the lock must not stall the tracker
    subscription =
        feed.events()
            .onBackpressureBuffer(10_000, _ -> countDropped(), BufferOverflowStrategy.DROP_LATEST)
            .publishOn(analytics)
            .subscribe(event -> safely(() -> accept(event), "event"));
    latencySubscription =
        feed.latencies()
            .publishOn(analytics)
            .subscribe(latency -> safely(() -> onLatency(latency), "latency"));
  }

  /**
   * Seeds from the execution log once the application is up, so the runs that recovery marked
   * aborted are in it. The read is reactive, so nothing waits on the init thread.
   */
  @EventListener(ApplicationReadyEvent.class)
  /* default */ void seedFromLog() {
    if (logStore != null) {
      seedSafely().subscribe();
    }
  }

  // A failed read must say so: nothing else would.
  /* default */ Mono<Void> seedSafely() {
    final Instant from = clock.instant().minus(RETENTION);
    return Flux.fromIterable(SEEDED_TYPES)
        .concatMap(type -> logStore.ofType(type, from))
        .collectList()
        .doOnNext(this::seed)
        .onErrorResume(e -> {
          log.atWarn().setCause(e).log("Could not seed the run analytics from the log");
          return Mono.empty();
        })
        .then();
  }

  /** Stops following the feed. */
  @PreDestroy
  /* default */ void stop() {
    if (subscription != null) {
      subscription.dispose();
    }
    if (latencySubscription != null) {
      latencySubscription.dispose();
    }
    analytics.dispose();
  }

  /** What the aggregator keeps per minute. */
  private static final class Bucket {
    private final Map<String, Integer> byStatus = new TreeMap<>();
    private final double[] durations = new double[SAMPLES];
    private int durationCount;
    private final double[] waits = new double[SAMPLES];
    private int waitCount;
    private final List<String> failedRuns = new ArrayList<>();
    private final Map<String, double[]> modules = new TreeMap<>();
    private final Samples start = new Samples();
    private final Samples handoff = new Samples();
    private final Map<NodeKey, NodeStat> nodes = new HashMap<>();

    private void addNode(
        final NodeKey key,
        final String module,
        final boolean failed,
        final double ms,
        final String executionId) {
      NodeStat stat = nodes.get(key);
      if (stat == null) {
        if (nodes.size() >= MAX_NODE_KEYS) {
          return;
        }
        stat = new NodeStat(module);
        nodes.put(key, stat);
      }
      stat.runs++;
      stat.failures += failed ? 1 : 0;
      stat.lastExecutionId = executionId;
      if (ms >= 0) {
        stat.timed++;
        reserve(stat.samples, stat.timed, ms, NODE_SAMPLES);
      }
    }

    private void addWait(final double wait) {
      waitCount++;
      reserve(waits, waitCount, wait);
    }

    private void addRun(final String executionId, final String status, final double ms) {
      byStatus.merge(status, 1, Integer::sum);
      if (ms >= 0) {
        durationCount++;
        reserve(durations, durationCount, ms);
      }
      if (FAILED.contains(status) && failedRuns.size() < FAILED_IDS) {
        failedRuns.add(executionId);
      }
    }

    /** Reservoir sampling: after {@code seen} values, each one is kept with equal chance. */
    private static void reserve(final double[] sample, final int seen, final double value) {
      reserve(sample, seen, value, SAMPLES);
    }

    private static void reserve(
        final double[] sample, final int seen, final double value, final int size) {
      if (seen <= size) {
        sample[seen - 1] = value;
      } else {
        final int slot = ThreadLocalRandom.current().nextInt(seen);
        if (slot < size) {
          sample[slot] = value;
        }
      }
    }

    /** A copy to read without the lock; the failed runs and module rows are not needed for it. */
    private Bucket copy() {
      final Bucket c = new Bucket();
      c.byStatus.putAll(byStatus);
      System.arraycopy(durations, 0, c.durations, 0, SAMPLES);
      c.durationCount = durationCount;
      System.arraycopy(waits, 0, c.waits, 0, SAMPLES);
      c.waitCount = waitCount;
      c.start.load(start);
      c.handoff.load(handoff);
      return c;
    }

    private List<Double> sampledDurations() {
      return Arrays.stream(durations, 0, Math.min(durationCount, SAMPLES)).boxed().toList();
    }

    private List<Double> sampledWaits() {
      return Arrays.stream(waits, 0, Math.min(waitCount, SAMPLES)).boxed().toList();
    }
  }

  /** Up to {@value #SAMPLES} values of one minute, chosen by reservoir sampling. */
  private static final class Samples {
    private final double[] values = new double[SAMPLES];
    private int count;

    private void add(final double value) {
      count++;
      Bucket.reserve(values, count, value);
    }

    private void load(final Samples from) {
      System.arraycopy(from.values, 0, values, 0, SAMPLES);
      count = from.count;
    }

    private List<Double> list() {
      return Arrays.stream(values, 0, Math.min(count, SAMPLES)).boxed().toList();
    }
  }

  /** A node of a workflow of a session. */
  private record NodeKey(String sessionId, String workflowId, String nodeId) {}

  /** What one node did in one minute. */
  private static final class NodeStat {
    private final String module;
    private long runs;
    private long failures;
    private int timed;
    private final double[] samples = new double[NODE_SAMPLES];
    private String lastExecutionId;

    private NodeStat(final String module) {
      this.module = module;
    }
  }

  /** A run that has not ended. */
  private static final class RunState {
    private final String sessionId;
    private final String workflowId;
    private Instant queuedAt;
    private Instant startedAt;
    private final Set<String> nodesSeen = new HashSet<>();
    private final Set<String> nodesDone = new HashSet<>();
    private final Map<String, Instant> nodeStarted = new HashMap<>();
    private boolean paused;

    private RunState(final String sessionId, final String workflowId) {
      this.sessionId = sessionId;
      this.workflowId = workflowId;
    }
  }

  /**
   * A control command, for marking charts.
   *
   * @param time epoch milliseconds
   * @param executionId the run it addressed
   * @param sessionId its session, or null
   * @param workflowId its workflow, or null
   * @param command the command name
   * @param actor who sent it, or null for the API
   * @param applied true if applied, false if rejected
   * @param reason why it was rejected, or null
   */
  public record Annotation(
      long time,
      String executionId,
      String sessionId,
      String workflowId,
      String command,
      String actor,
      boolean applied,
      String reason) {}

  /**
   * One minute of the run heat strip.
   *
   * @param time epoch milliseconds of the minute
   * @param runs runs that ended in it
   * @param failed how many of them failed
   * @param failedRuns ids of some of the failed runs, so a click can open one
   */
  public record HeatCell(long time, int runs, int failed, List<String> failedRuns) {

    /** Keeps an immutable copy of the ids. */
    public HeatCell {
      failedRuns = List.copyOf(failedRuns);
    }
  }

  /**
   * How one plugin type did.
   *
   * @param module the plugin type
   * @param executions nodes that ended
   * @param failures how many failed
   * @param avgMs mean node duration in milliseconds
   */
  public record ModuleRow(String module, long executions, long failures, double avgMs) {}

  /**
   * How one node of one workflow in one session did.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param nodeId the node
   * @param module the node's plugin type
   * @param runs times it ended
   * @param failures how many of them failed
   * @param p50Ms median duration in milliseconds over the sampled runs, 0 when none was timed
   * @param p95Ms 95th percentile duration in milliseconds over the sampled runs
   * @param lastExecutionId the newest run it ended in
   */
  public record NodeRow(
      String sessionId,
      String workflowId,
      String nodeId,
      String module,
      long runs,
      long failures,
      double p50Ms,
      double p95Ms,
      String lastExecutionId) {}

  /**
   * How one workflow did. A workflow is known by its id alone, so two sessions that use the same id
   * share a row.
   *
   * @param workflowId the workflow
   * @param runs runs that ended
   * @param failures how many of them failed or timed out
   * @param p50Ms median run duration in milliseconds over the sampled runs, 0 when none was timed
   * @param p95Ms 95th percentile run duration in milliseconds over the sampled runs
   */
  public record WorkflowRow(
      String workflowId, long runs, long failures, double p50Ms, double p95Ms) {}

  /**
   * A run in progress.
   *
   * @param executionId the run
   * @param sessionId its session
   * @param workflowId its workflow
   * @param startedAt epoch milliseconds
   * @param elapsedMs time since it started
   * @param nodesDone nodes that ended
   * @param nodesSeen nodes that have started or ended
   * @param p95Ms the workflow's usual p95 duration over the last day, or null when unknown
   * @param paused whether the last pause or resume command applied to it was a pause
   * @param currentNodes the nodes that have started and not ended, by id
   */
  public record LiveRun(
      String executionId,
      String sessionId,
      String workflowId,
      long startedAt,
      long elapsedMs,
      int nodesDone,
      int nodesSeen,
      @Nullable Double p95Ms,
      boolean paused,
      List<String> currentNodes) {

    /** Keeps an immutable copy of the node ids. */
    public LiveRun {
      currentNodes = List.copyOf(currentNodes);
    }
  }

  /**
   * Takes what the durable log remembers of the last day into the aggregates: finished runs with
   * their durations, and control commands. Per-node figures and queue waits are not in the log, so
   * they start empty.
   *
   * @param events the log, oldest first
   */
  public synchronized void seed(final List<ExecutionLogEvent> events) {
    final Instant from = clock.instant().minus(RETENTION);
    final Map<String, Instant> started = new HashMap<>();
    final Map<String, ExecutionLogEvent> owners = new HashMap<>();
    for (final ExecutionLogEvent e : events) {
      switch (e.type()) {
        case RUN_STARTED -> {
          started.put(e.executionId(), e.timestamp());
          owners.put(e.executionId(), e);
        }
        case RUN_FINISHED, RUN_ABORTED -> seedRun(e, started.get(e.executionId()), from);
        case CONTROL_APPLIED, CONTROL_REJECTED -> seedControl(e, owners.get(e.executionId()), from);
        default -> {
          // nodes, resumes and idempotency keys carry nothing to aggregate
        }
      }
    }
    seeded = true;
    countedLive.clear();
  }

  private void seedRun(final ExecutionLogEvent e, final Instant start, final Instant from) {
    if (e.timestamp().isBefore(from)
        || e.status() == null
        || countedLive.contains(e.executionId())) {
      return;
    }
    final RunState run = new RunState(e.sessionId(), e.workflowId());
    final double ms = start == null ? -1 : Duration.between(start, e.timestamp()).toMillis();
    buckets(run, e.timestamp()).forEach(b -> b.addRun(e.executionId(), e.status(), ms));
  }

  private void seedControl(
      final ExecutionLogEvent e, final ExecutionLogEvent owner, final Instant from) {
    final String status = e.status();
    if (e.timestamp().isBefore(from) || status == null) {
      return;
    }
    final boolean applied = e.type() == ExecutionLogEvent.Type.CONTROL_APPLIED;
    final Map<String, Object> payload = e.payload();
    final Map<String, Object> fields = payload == null ? Map.of() : payload;
    // older logs only have the text "<Command> [by <actor>]", and ": <reason>" when rejected
    final String[] parts = status.split(": ", 2);
    final var named = LOGGED_COMMAND.matcher(parts[0]);
    addAnnotation(
        new Annotation(
            e.timestamp().toEpochMilli(),
            e.executionId(),
            owner == null ? null : owner.sessionId(),
            owner == null ? null : owner.workflowId(),
            commandOf(fields, parts[0], named),
            actorOf(fields, named),
            applied,
            applied ? null : reasonOf(fields, parts)));
  }

  private static String commandOf(
      final Map<String, Object> fields, final String head, final java.util.regex.Matcher named) {
    if (fields.get(ExecutionLogEvent.COMMAND_KEY) instanceof String typed) {
      return typed;
    }
    return named.matches() ? named.group(1) : head;
  }

  private static String actorOf(
      final Map<String, Object> fields, final java.util.regex.Matcher named) {
    if (fields.containsKey(ExecutionLogEvent.COMMAND_KEY)) {
      return (String) fields.get(ExecutionLogEvent.ACTOR_KEY);
    }
    return named.matches() ? named.group(2) : null;
  }

  private static String reasonOf(final Map<String, Object> fields, final String... parts) {
    if (fields.containsKey(ExecutionLogEvent.COMMAND_KEY)) {
      return (String) fields.get(ExecutionLogEvent.REASON_KEY);
    }
    return parts.length < 2 ? null : parts[1];
  }

  /**
   * Takes one event into the aggregates.
   *
   * @param event the event
   */
  public synchronized void accept(final ExecutionEvent event) {
    switch (event) {
      case ExecutionEvent.WorkflowStatusChanged e -> onRun(e);
      case ExecutionEvent.NodeStatusChanged e -> onNode(e);
      case ExecutionEvent.ControlOutcome e -> onControl(e);
      default -> {
        // log lines and gaps carry nothing to aggregate
      }
    }
  }

  private void onControl(final ExecutionEvent.ControlOutcome e) {
    final RunState run = live.get(e.executionId());
    if (run != null && e.applied()) {
      if (e.command().startsWith("PauseWorkflow")) {
        run.paused = true;
      } else if (e.command().startsWith("ResumeWorkflow")) {
        run.paused = false;
      }
    }
    addAnnotation(
        new Annotation(
            e.timestamp().toEpochMilli(),
            e.executionId(),
            e.sessionId(),
            e.workflowId(),
            e.command(),
            e.actor(),
            e.applied(),
            e.reason()));
  }

  private void addAnnotation(final Annotation annotation) {
    controlLog.add(annotation);
    while (controlLog.size() > MAX_ANNOTATIONS) {
      controlLog.remove(0);
    }
  }

  private void onNode(final ExecutionEvent.NodeStatusChanged e) {
    final RunState run =
        live.computeIfAbsent(e.executionId(), _ -> new RunState(e.sessionId(), e.workflowId()));
    run.nodesSeen.add(e.nodeId());
    if (e.status() == RunStatus.RUNNING) {
      run.nodeStarted.putIfAbsent(e.nodeId(), e.timestamp());
    } else if (e.status().isTerminal() && run.nodesDone.add(e.nodeId())) {
      final Instant started = run.nodeStarted.remove(e.nodeId());
      final double ms = started == null ? 0 : Duration.between(started, e.timestamp()).toMillis();
      final boolean failed = FAILED.contains(e.status().name());
      final List<Bucket> bs = buckets(run, e.timestamp());
      for (final Bucket b : bs) {
        final double[] stat = b.modules.computeIfAbsent(e.module(), _ -> new double[3]);
        stat[0]++;
        stat[1] += failed ? 1 : 0;
        stat[2] += ms;
      }
      // per node only in the server's bucket; a session or workflow reads it from there
      bs.get(0)
          .addNode(
              new NodeKey(run.sessionId, run.workflowId, e.nodeId()),
              e.module(),
              failed,
              started == null ? -1 : ms,
              e.executionId());
    }
  }

  /* default */ synchronized void onLatency(final EngineLatency l) {
    final RunState run = new RunState(l.sessionId(), l.workflowId());
    buckets(run, clock.instant())
        .forEach(b -> (l.stage() == EngineLatency.Stage.START ? b.start : b.handoff).add(l.ms()));
  }

  private void onRun(final ExecutionEvent.WorkflowStatusChanged e) {
    final RunState run =
        live.computeIfAbsent(e.executionId(), _ -> new RunState(e.sessionId(), e.workflowId()));
    if (e.status() == RunStatus.QUEUED) {
      run.queuedAt = e.timestamp();
    } else if (e.status() == RunStatus.RUNNING && run.startedAt == null) {
      run.startedAt = e.timestamp();
      if (run.queuedAt != null) {
        final double wait = Duration.between(run.queuedAt, e.timestamp()).toMillis();
        buckets(run, e.timestamp()).forEach(b -> b.addWait(wait));
      }
    } else if (e.status().isTerminal()) {
      live.remove(e.executionId());
      if (!seeded) {
        countedLive.add(e.executionId());
      }
      final double ms =
          run.startedAt == null ? -1 : Duration.between(run.startedAt, e.timestamp()).toMillis();
      buckets(run, e.timestamp()).forEach(b -> b.addRun(e.executionId(), e.status().name(), ms));
    }
  }

  /** The buckets of the minute for the server, the run's session and its workflow. */
  private List<Bucket> buckets(final RunState run, final Instant at) {
    final long minute = at.toEpochMilli() / MINUTE;
    final long oldest = minute - RETENTION.toMinutes();
    for (final NavigableMap<Long, Bucket> series : scopes.values()) {
      series.headMap(oldest, false).clear();
    }
    // before the keys are chosen: a scope with nothing left frees its place among the tracked
    // sessions and workflows
    scopes.values().removeIf(NavigableMap::isEmpty);
    final List<Bucket> out = new ArrayList<>(3);
    out.add(bucket(GLOBAL, minute));
    out.add(bucket(scopeKey("session:", run.sessionId), minute));
    out.add(bucket(scopeKey(WORKFLOW_SCOPE, run.workflowId), minute));
    return out;
  }

  /** The key of a session or workflow, or its "other" key when too many are already tracked. */
  private String scopeKey(final String kind, final String id) {
    final String key = kind + id;
    if (id == null || scopes.containsKey(key)) {
      return id == null ? kind + OTHER : key;
    }
    final long tracked = scopes.keySet().stream().filter(k -> k.startsWith(kind)).count();
    return tracked >= MAX_SCOPES ? kind + OTHER : key;
  }

  private Bucket bucket(final String scope, final long minute) {
    return scopes
        .computeIfAbsent(scope, _ -> new TreeMap<>())
        .computeIfAbsent(minute, _ -> new Bucket());
  }

  /** The buckets of a scope within the range ending now; empty for an unknown scope. */
  private NavigableMap<Long, Bucket> within(final String scope, final Duration range) {
    final NavigableMap<Long, Bucket> all = scopes.get(scope);
    if (all == null) {
      return new TreeMap<>();
    }
    final long now = clock.millis() / MINUTE;
    return all.subMap(now - range.toMinutes(), true, now, true);
  }

  private static double percentile(final List<Double> samples, final double p) {
    final List<Double> sorted = samples.stream().sorted().toList();
    return sorted.get((int) Math.min(sorted.size() - 1, Math.ceil(p * sorted.size()) - 1));
  }

  /**
   * History of the run aggregates. Series are {@code runs.finished}, {@code runs.<STATUS>}, {@code
   * duration.p50|p95|p99} and {@code queue.wait.p95}, in milliseconds; a minute without data has no
   * point.
   *
   * @param scope the scope
   * @param names series names or prefixes to return
   * @param range how far back
   * @return series name to points
   */
  @SuppressWarnings("PMD.AvoidSynchronizedStatement")
  public Map<String, List<MetricsSampler.Point>> series(
      final String scope, final List<String> names, final Duration range) {
    final Map<String, List<MetricsSampler.Point>> out = new TreeMap<>();
    // copy under the lock, sort outside it: a chart over 24 h must not hold up the feed
    final NavigableMap<Long, Bucket> copy = new TreeMap<>();
    synchronized (this) {
      within(scope, range).forEach((minute, b) -> copy.put(minute, b.copy()));
    }
    copy.forEach((minute, b) -> {
      final Map<String, Double> values = new TreeMap<>();
      if (!b.byStatus.isEmpty()) {
        values.put("runs.finished", (double) b.byStatus.values().stream().mapToInt(i -> i).sum());
        b.byStatus.forEach((status, n) -> values.put("runs." + status, (double) n));
      }
      if (b.durationCount > 0) {
        values.put("duration.p50", percentile(b.sampledDurations(), 0.5));
        values.put("duration.p95", percentile(b.sampledDurations(), 0.95));
        values.put("duration.p99", percentile(b.sampledDurations(), 0.99));
      }
      if (b.waitCount > 0) {
        values.put("queue.wait.p95", percentile(b.sampledWaits(), 0.95));
      }
      putOverhead(values, "overhead.start", b.start.list());
      putOverhead(values, "overhead.handoff", b.handoff.list());
      values.forEach((name, v) -> {
        if (names.stream().anyMatch(name::startsWith)) {
          out.computeIfAbsent(name, _ -> new ArrayList<>())
              .add(new MetricsSampler.Point(minute * MINUTE, v));
        }
      });
    });
    return out;
  }

  private static void putOverhead(
      final Map<String, Double> values, final String name, final List<Double> samples) {
    if (!samples.isEmpty()) {
      values.put(name + ".p50", percentile(samples, 0.5));
      values.put(name + ".p95", percentile(samples, 0.95));
    }
  }

  /**
   * The aggregates of the last hour as single values: {@code runs.finished}, {@code runs.<STATUS>},
   * {@code runs.failed}, {@code duration.p50}, {@code duration.p95}, {@code overhead.start.p95} and
   * {@code overhead.handoff.p95} in milliseconds.
   *
   * @param scope the scope
   * @return name to value; empty for an unknown scope or nothing in the hour
   */
  @SuppressWarnings("PMD.AvoidSynchronizedStatement")
  public Map<String, Double> snapshot(final String scope) {
    final Map<String, Double> out = new TreeMap<>();
    final List<Double> durations = new ArrayList<>();
    final List<Double> starts = new ArrayList<>();
    final List<Double> handoffs = new ArrayList<>();
    double finished = 0;
    double failed = 0;
    final List<Bucket> copy;
    synchronized (this) {
      copy = within(scope, Duration.ofHours(1)).values().stream().map(Bucket::copy).toList();
    }
    for (final Bucket b : copy) {
      for (final Map.Entry<String, Integer> s : b.byStatus.entrySet()) {
        out.merge("runs." + s.getKey(), (double) s.getValue(), Double::sum);
        finished += s.getValue();
        if (FAILED.contains(s.getKey())) {
          failed += s.getValue();
        }
      }
      durations.addAll(b.sampledDurations());
      starts.addAll(b.start.list());
      handoffs.addAll(b.handoff.list());
    }
    if (!starts.isEmpty()) {
      out.put("overhead.start.p95", percentile(starts, 0.95));
    }
    if (!handoffs.isEmpty()) {
      out.put("overhead.handoff.p95", percentile(handoffs, 0.95));
    }
    if (finished > 0) {
      out.put("runs.finished", finished);
      out.put("runs.failed", failed);
    }
    if (!durations.isEmpty()) {
      out.put("duration.p50", percentile(durations, 0.5));
      out.put("duration.p95", percentile(durations, 0.95));
    }
    return out;
  }

  /**
   * One cell per minute that had runs.
   *
   * @param scope the scope
   * @param range how far back
   * @return the cells, oldest first
   */
  public synchronized List<HeatCell> heatmap(final String scope, final Duration range) {
    final List<HeatCell> out = new ArrayList<>();
    within(scope, range)
        .forEach((minute, b) -> {
          final int runs = b.byStatus.values().stream().mapToInt(i -> i).sum();
          final int failed =
              b.byStatus.entrySet().stream()
                  .filter(e -> FAILED.contains(e.getKey()))
                  .mapToInt(Map.Entry::getValue)
                  .sum();
          if (runs > 0) {
            out.add(new HeatCell(minute * MINUTE, runs, failed, b.failedRuns));
          }
        });
    return out;
  }

  /**
   * How each plugin type did within the range, busiest first.
   *
   * @param scope the scope
   * @param range how far back
   * @return one row per plugin type
   */
  public synchronized List<ModuleRow> modules(final String scope, final Duration range) {
    final Map<String, double[]> sum = new TreeMap<>();
    within(scope, range)
        .values()
        .forEach(b ->
            b.modules.forEach((module, stat) -> {
              final double[] total = sum.computeIfAbsent(module, _ -> new double[3]);
              for (int i = 0; i < total.length; i++) {
                total[i] += stat[i];
              }
            }));
    return sum.entrySet().stream()
        .map(e ->
            new ModuleRow(
                e.getKey(),
                (long) e.getValue()[0],
                (long) e.getValue()[1],
                e.getValue()[2] / e.getValue()[0]))
        .sorted((a, b) -> Long.compare(b.executions(), a.executions()))
        .toList();
  }

  /**
   * How each node did within the range, slowest first.
   *
   * @param scope the scope: the server, or one session or workflow
   * @param range how far back
   * @param limit most rows returned
   * @return one row per node of a workflow of a session, by 95th percentile duration, highest first
   */
  public synchronized List<NodeRow> nodes(
      final String scope, final Duration range, final int limit) {
    final Map<NodeKey, NodeStat> sum = new HashMap<>();
    final Map<NodeKey, List<Double>> pooled = new HashMap<>();
    within(GLOBAL, range)
        .values()
        .forEach(b ->
            b.nodes.forEach((key, stat) -> {
              if (inScope(scope, key)) {
                final NodeStat total = sum.computeIfAbsent(key, _ -> new NodeStat(stat.module));
                total.runs += stat.runs;
                total.failures += stat.failures;
                total.lastExecutionId = stat.lastExecutionId;
                final List<Double> samples = pooled.computeIfAbsent(key, _ -> new ArrayList<>());
                for (int i = 0; i < Math.min(stat.timed, NODE_SAMPLES); i++) {
                  samples.add(stat.samples[i]);
                }
              }
            }));
    return sum.entrySet().stream()
        .map(e -> {
          final List<Double> samples = pooled.get(e.getKey());
          final NodeStat t = e.getValue();
          return new NodeRow(
              e.getKey().sessionId(),
              e.getKey().workflowId(),
              e.getKey().nodeId(),
              t.module,
              t.runs,
              t.failures,
              samples.isEmpty() ? 0 : percentile(samples, 0.5),
              samples.isEmpty() ? 0 : percentile(samples, 0.95),
              t.lastExecutionId);
        })
        .sorted(Comparator.comparingDouble(NodeRow::p95Ms).reversed())
        .limit(limit)
        .toList();
  }

  /**
   * How each workflow did within the range, slowest first. Workflows beyond the {@value
   * #MAX_SCOPES} tracked on their own are not listed.
   *
   * @param range how far back
   * @param limit most rows returned
   * @return one row per workflow that had runs, by 95th percentile duration, highest first
   */
  public synchronized List<WorkflowRow> workflows(final Duration range, final int limit) {
    return scopes.keySet().stream()
        .filter(k -> k.startsWith(WORKFLOW_SCOPE) && !(WORKFLOW_SCOPE + OTHER).equals(k))
        .map(k -> workflowRow(k, range))
        .flatMap(Optional::stream)
        .sorted(Comparator.comparingDouble(WorkflowRow::p95Ms).reversed())
        .limit(limit)
        .toList();
  }

  private Optional<WorkflowRow> workflowRow(final String scope, final Duration range) {
    long runs = 0;
    long failures = 0;
    final List<Double> durations = new ArrayList<>();
    for (final Bucket b : within(scope, range).values()) {
      for (final Map.Entry<String, Integer> s : b.byStatus.entrySet()) {
        runs += s.getValue();
        if (FAILED.contains(s.getKey())) {
          failures += s.getValue();
        }
      }
      durations.addAll(b.sampledDurations());
    }
    if (runs == 0) {
      return Optional.empty();
    }
    return Optional.of(
        new WorkflowRow(
            scope.substring(WORKFLOW_SCOPE.length()),
            runs,
            failures,
            durations.isEmpty() ? 0 : percentile(durations, 0.5),
            durations.isEmpty() ? 0 : percentile(durations, 0.95)));
  }

  private static boolean inScope(final String scope, final NodeKey key) {
    return GLOBAL.equals(scope)
        || scope.equals("session:" + key.sessionId())
        || scope.equals(WORKFLOW_SCOPE + key.workflowId());
  }

  /**
   * The runs in progress, longest running first.
   *
   * @return one entry per run that has started and not ended
   */
  public synchronized List<LiveRun> liveRuns() {
    final long now = clock.millis();
    // one sort per workflow, not one per run
    final Map<String, Optional<Double>> baselines = new HashMap<>();
    return live.entrySet().stream()
        .filter(e -> e.getValue().startedAt != null)
        .map(e -> {
          final RunState r = e.getValue();
          return new LiveRun(
              e.getKey(),
              r.sessionId,
              r.workflowId,
              r.startedAt.toEpochMilli(),
              now - r.startedAt.toEpochMilli(),
              r.nodesDone.size(),
              r.nodesSeen.size(),
              baselines
                  .computeIfAbsent(r.workflowId, id -> Optional.ofNullable(baseline(id)))
                  .orElse(null),
              r.paused,
              r.nodeStarted.keySet().stream().sorted().toList());
        })
        .sorted((a, b) -> Long.compare(b.elapsedMs(), a.elapsedMs()))
        .toList();
  }

  /** The workflow's p95 duration over its kept buckets, or null without samples. */
  private Double baseline(final String workflowId) {
    final NavigableMap<Long, Bucket> all = scopes.get(WORKFLOW_SCOPE + workflowId);
    if (all == null) {
      return null;
    }
    final List<Double> pooled = new ArrayList<>();
    all.values().forEach(b -> pooled.addAll(b.sampledDurations()));
    return pooled.isEmpty() ? null : percentile(pooled, 0.95);
  }

  /**
   * Control commands within the range, for marking charts.
   *
   * @param scope the scope; commands whose run is outside it are left out
   * @param range how far back
   * @return the annotations, oldest first
   */
  public synchronized List<Annotation> annotations(final String scope, final Duration range) {
    final long from = clock.millis() - range.toMillis();
    return controlLog.stream()
        .filter(a -> a.time() >= from)
        // seeded commands are added after live ones: keep the documented order
        .sorted(Comparator.comparingLong(Annotation::time))
        .filter(a ->
            GLOBAL.equals(scope)
                || scope.equals("session:" + a.sessionId())
                || scope.equals(WORKFLOW_SCOPE + a.workflowId()))
        .toList();
  }
}
