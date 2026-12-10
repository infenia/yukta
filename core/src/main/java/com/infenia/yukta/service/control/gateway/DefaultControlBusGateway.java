// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.gateway;

import com.infenia.yukta.message.Message;
import com.infenia.yukta.model.control.SchedulerLimits;
import com.infenia.yukta.model.execution.TaskProgress;
import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.model.execution.WorkflowProgress;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.plugin.control.ControlActor;
import com.infenia.yukta.plugin.control.ControlRequest;
import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.AnswerInputCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.EscalateInputCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.NodeSignalCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.PauseWorkflowCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.ResumeWorkflowCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.StopWorkflowCommand;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.control.StopMode;
import com.infenia.yukta.security.AuditRecord;
import com.infenia.yukta.security.AuditSink;
import com.infenia.yukta.service.ConflictException;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.archive.ExecutionArchive;
import com.infenia.yukta.service.control.ControlBusService;
import com.infenia.yukta.service.log.ExecutionLogEvent;
import com.infenia.yukta.service.log.ExecutionLogStore;
import com.infenia.yukta.service.orchestrator.WorkflowOrchestrator;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import com.infenia.yukta.service.review.ControlAwaitingApprovalException;
import com.infenia.yukta.service.review.ControlRejectedException;
import com.infenia.yukta.service.review.ControlReviewer;
import com.infenia.yukta.service.runtime.ControlAudit;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.ExecutionScheduler;
import com.infenia.yukta.service.runtime.store.ExecutionControlStore;
import com.infenia.yukta.service.workflow.store.PreparedWorkflowCache;
import com.infenia.yukta.service.workflow.store.WorkflowDefinitionStore;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Default implementation of the {@link ControlBusGateway}.
 *
 * <p>Starts go to {@code WorkflowStarter}, node commands to {@code NodeCommands}, restarts to
 * {@code RestartCoordinator} and read-only views to {@code ExecutionQueries}. Every command that
 * changes a run is reviewed by the supervisors and audited here or in {@code DirectiveDispatcher};
 * people and engines reach it through {@code SupervisedControl}, never directly.
 */
@Slf4j
@Service
@Primary
@SuppressWarnings({
  "PMD.ExcessiveImports",
  "PMD.CouplingBetweenObjects",
  "PMD.TooManyMethods",
  "PMD.AvoidDuplicateLiterals",
  "PMD.GodClass",
  "PMD.ExcessivePublicCount",
})
public class DefaultControlBusGateway implements ControlBusGateway, RestartCompletionSink {

  /** The number of live runs of a workflow in a session that addresses a call unambiguously. */
  private static final int SINGLE_LIVE_RUN = 1;

  /** What the command-sending parts share. */
  private final ControlDispatch dispatch;

  /** Commands for one node of a live run. */
  private final NodeCommands nodes;

  /** Restarts of runs. */
  private final RestartCoordinator restarts;

  /** Read-only views of executions and node state. */
  private final ExecutionQueries queries;

  /** The control bus service for low-level plugin and message operations. */
  private final ControlBusService controlBusService;

  /** The task tracker service for tracking execution tasks. */
  private final TaskTrackerService taskTracker;

  /** The execution control registry for managing active executions. */
  private final ExecutionControlStore executionControlStore;

  /** Limits and queues concurrent executions. */
  private final ExecutionScheduler executionScheduler;

  /** Records changes that do not go through a run's command queue. */
  private final ExecutionLogStore executionLog;

  /** Orders a limits change and its log entry. */
  private final ReentrantLock limitsLock = new ReentrantLock();

  /** Receives every audit record besides the log, if a module provides one. */
  @Nullable private AuditSink auditSink;

  /** Starts executions. */
  private final WorkflowStarter starter;

  /** Asks the supervisors about commands that do not pass through the dispatcher. */
  private ControlReviewer reviewer;

  /**
   * Creates the gateway.
   *
   * @param controlBusService delivers the control commands
   * @param taskTracker tracks runs
   * @param executionControlStore finds live runs
   * @param executionArchive finished runs that can be restarted
   * @param orchestrator prepares and runs workflows
   * @param workflowDefinitionStore the stored definitions
   * @param preparedWorkflowCache prepared workflows
   * @param executionScheduler limits and queues executions
   * @param startIdempotency makes starts safe to retry
   * @param executionLog records changes that belong to no run's command queue
   */
  @SuppressWarnings("PMD.ExcessiveParameterList")
  public DefaultControlBusGateway(
      final ControlBusService controlBusService,
      final TaskTrackerService taskTracker,
      final ExecutionControlStore executionControlStore,
      final ExecutionArchive executionArchive,
      final WorkflowOrchestrator orchestrator,
      final WorkflowDefinitionStore workflowDefinitionStore,
      final PreparedWorkflowCache preparedWorkflowCache,
      final ExecutionScheduler executionScheduler,
      final StartIdempotency startIdempotency,
      final ExecutionLogStore executionLog) {
    this.controlBusService = controlBusService;
    this.taskTracker = taskTracker;
    this.executionControlStore = executionControlStore;
    this.executionScheduler = executionScheduler;
    this.executionLog = executionLog;
    this.dispatch = new ControlDispatch(this, executionControlStore);
    this.nodes = new NodeCommands(this, executionControlStore);
    this.restarts =
        new RestartCoordinator(this, executionControlStore, executionArchive, startIdempotency);
    this.queries = new ExecutionQueries(taskTracker);
    this.starter =
        new WorkflowStarter(
            workflowDefinitionStore,
            preparedWorkflowCache,
            orchestrator,
            executionScheduler,
            startIdempotency);
  }

  // --- Plugin & Message Management ---

  private <T> Mono<Void> emit(final Message<T> signal) {
    return Mono.defer(
            () -> {
              log.atTrace()
                  .addKeyValue("sourceNodeId", signal.sourceNodeId())
                  .addKeyValue("priority", signal.priority())
                  .log("Emitting message to control bus");
              return controlBusService.emit(signal);
            })
        .doOnSuccess(_ ->
            log.atDebug()
                .addKeyValue("sourceNodeId", signal.sourceNodeId())
                .log("Message emitted successfully"))
        .doOnError(err -> logEmitFailure(signal.sourceNodeId(), err));
  }

  /** A refusal by a supervisor is an intended outcome: INFO without a trace, not ERROR. */
  private static void logEmitFailure(final String sourceNodeId, final Throwable err) {
    if (err instanceof ControlRejectedException
        || err instanceof ControlAwaitingApprovalException) {
      log.atInfo()
          .addKeyValue("sourceNodeId", sourceNodeId)
          .addKeyValue("reason", err.getMessage())
          .log("Control command refused");
    } else {
      log.atError()
          .setCause(err)
          .addKeyValue("sourceNodeId", sourceNodeId)
          .log("Failed to emit message");
    }
  }

  @Override
  @SuppressWarnings("PMD.UseObjectForClearerAPI")
  public Mono<Message<?>> sendCommand(
      final String sessionId,
      final String workflowId,
      @Nullable final String executionId,
      final String nodeId,
      final Message<?> command) {
    return bypassesInputReview(command)
        ? Mono.error(
            new ControlRejectedException("Input requests are answered with the input commands"))
        : Mono.defer(() -> {
          final String run = resolveRun(sessionId, workflowId, executionId);
          final NodeSignalCommand signal = new NodeSignalCommand(run, nodeId, command.payload());
          return reviewedAndLogged(
              signal, signal.opName(), deliver(workflowId, run, nodeId, command));
        });
  }

  /**
   * The one live run a node-level call addresses. Workflow ids are only unique within a session,
   * and node ids within a run, so the call must name the session and, when the session has several
   * live runs of the workflow, the run.
   */
  private String resolveRun(
      final String sessionId, final String workflowId, @Nullable final String executionId) {
    final List<String> runs =
        executionControlStore.findAllActiveByWorkflow(sessionId, workflowId).stream()
            .map(ExecutionControl::executionId)
            .filter(id -> executionId == null || executionId.equals(id))
            .toList();
    if (runs.isEmpty()) {
      throw new NotFoundException(
          "No live run of workflow " + workflowId + " in session " + sessionId);
    }
    if (runs.size() > SINGLE_LIVE_RUN) {
      throw new ConflictException(
          "Session "
              + sessionId
              + " has "
              + runs.size()
              + " live runs of workflow "
              + workflowId
              + "; name the executionId");
    }
    return runs.getFirst();
  }

  /**
   * An answer would reach a waiting node here without reviewer or audit; the input commands have
   * both.
   */
  private static boolean bypassesInputReview(final Message<?> command) {
    return command.payload() instanceof Map<?, ?> body
        && (body.containsKey("decision")
            || body.containsKey("executionId")
            || body.containsKey("requestId"));
  }

  private Mono<Message<?>> deliver(
      final String workflowId,
      final String executionId,
      final String nodeId,
      final Message<?> command) {
    return Mono.defer(
            () -> {
              log.atDebug()
                  .addKeyValue("workflowId", workflowId)
                  .addKeyValue("nodeId", nodeId)
                  .log("Sending command to node");
              return controlBusService.sendCommand(workflowId, executionId, nodeId, command);
            })
        .doOnSuccess(_ ->
            log.atDebug()
                .addKeyValue("workflowId", workflowId)
                .addKeyValue("nodeId", nodeId)
                .log("Command sent and response received"))
        .doOnError(err ->
            log.atError()
                .setCause(err)
                .addKeyValue("workflowId", workflowId)
                .addKeyValue("nodeId", nodeId)
                .log("Failed to send command"));
  }

  // --- Configuration & Preparation ---

  @Override
  public Mono<Void> compileAndCacheWorkflow(
      final String sessionId, final WorkflowDefinition workflowDefinition) {
    return Mono.defer(
            () -> {
              log.atDebug()
                  .addKeyValue("sessionId", sessionId)
                  .addKeyValue("workflowId", workflowDefinition.workflowId())
                  .addKeyValue("nodeCount", workflowDefinition.nodes().size())
                  .addKeyValue("edgeCount", workflowDefinition.edges().size())
                  .log("Compiling and caching workflow");
              return starter.compileAndCache(sessionId, workflowDefinition);
            })
        .doOnSuccess(_ ->
            log.atDebug()
                .addKeyValue("sessionId", sessionId)
                .addKeyValue("workflowId", workflowDefinition.workflowId())
                .log("Workflow compiled and cached successfully"))
        .doOnError(err ->
            log.atError()
                .setCause(err)
                .addKeyValue("sessionId", sessionId)
                .addKeyValue("workflowId", workflowDefinition.workflowId())
                .log("Failed to compile and cache workflow"));
  }

  // --- Execution Control ---

  @Override
  public Mono<String> startWorkflow(
      final String sessionId,
      final String workflowId,
      final Map<String, Object> payload,
      final String idempotencyKey) {
    final var command =
        new ExecutionControlCommand.StartWorkflowCommand(
            sessionId, workflowId, payload, idempotencyKey);
    return starter.start(
        sessionId, workflowId, payload, idempotencyKey, start -> reviewedStart(command, start));
  }

  @Override
  public Mono<String> startDraft(
      final String sessionId, final WorkflowDefinition draft, final Map<String, Object> payload) {
    // reviewed and audited like any start: a test run runs the nodes' real code with the
    // session's credentials, so supervisors and the audit must see it
    final var command =
        new ExecutionControlCommand.StartWorkflowCommand(
            sessionId, draft.workflowId(), payload, null);
    return reviewedStart(command, Mono.defer(() -> starter.startDraft(sessionId, draft, payload)));
  }

  /**
   * Asks the supervisors about a start, runs it and records the outcome under the new run's id. A
   * start that needs approval is refused: there is no run yet to park the request on.
   */
  private Mono<String> reviewedStart(
      final ExecutionControlCommand.StartWorkflowCommand command, final Mono<String> start) {
    return Mono.deferContextual(context -> {
      final String actor = context.getOrDefault(ControlActor.CONTEXT_KEY, null);
      final String channel = ControlAudit.channel(context);
      final ControlRequest request =
          new ControlRequest(command, actor, command.sessionId(), command.workflowId());
      final Mono<Void> review = reviewer == null ? Mono.empty() : reviewer.review(request);
      return review
          .then(start)
          .doOnNext(executionId ->
              ControlAudit.record(
                  executionLog,
                  auditSink,
                  new AuditRecord(
                      true,
                      executionId,
                      "StartWorkflowCommand",
                      actor,
                      null,
                      Instant.now(),
                      channel)))
          .doOnError(error ->
              ControlAudit.record(
                  executionLog,
                  auditSink,
                  new AuditRecord(
                      false,
                      command.executionId(),
                      "StartWorkflowCommand",
                      actor,
                      error.getMessage(),
                      Instant.now(),
                      channel)));
    });
  }

  @Override
  public <T extends ExecutionControlCommand> Mono<Void> executeCommand(final Message<T> command) {
    final var commandType = command.payload().getClass().getSimpleName();
    log.atDebug().addKeyValue("commandType", commandType).log("Executing control command");
    return emit(command);
  }

  @Override
  public Mono<Void> pauseWorkflow(final String executionId) {
    return workflowCommand(new PauseWorkflowCommand(executionId), "pause");
  }

  @Override
  public Mono<Void> resumeWorkflow(final String executionId) {
    return workflowCommand(new ResumeWorkflowCommand(executionId), "resume");
  }

  private Mono<Void> workflowCommand(final ExecutionControlCommand command, final String verb) {
    final String executionId = command.executionId();
    return Mono.fromSupplier(() -> dispatch.findExecutionOrThrow(executionId))
        .flatMap(control -> executeCommand(ControlDispatch.buildCommand(command)))
        .doOnSubscribe(_ ->
            log.atDebug().addKeyValue("executionId", executionId).log("Going to {} workflow", verb))
        .doOnSuccess(_ ->
            log.atDebug()
                .addKeyValue("executionId", executionId)
                .log("Workflow {} command executed", verb))
        .doOnError(err ->
            log.atError()
                .setCause(err)
                .addKeyValue("executionId", executionId)
                .log("Failed to {} workflow", verb));
  }

  @Override
  public Mono<List<String>> stopWorkflow(
      final String sessionId, final String workflowId, final String reason, final StopMode mode) {
    return Mono.fromCallable(
            () -> {
              final var allExecutions =
                  executionControlStore.findAllActiveByWorkflow(sessionId, workflowId);
              if (allExecutions.isEmpty()) {
                throw new IllegalArgumentException(
                    "No active execution found for session: "
                        + sessionId
                        + ", workflow: "
                        + workflowId);
              }
              return allExecutions;
            })
        .flatMapMany(executions ->
            Flux.fromIterable(executions)
                .flatMap(control ->
                    executeCommand(
                            ControlDispatch.buildCommand(
                                new StopWorkflowCommand(control.executionId(), reason, mode)))
                        .thenReturn(control.executionId())))
        .collectList()
        .doOnSubscribe(_ ->
            log.atDebug()
                .addKeyValue("sessionId", sessionId)
                .addKeyValue("workflowId", workflowId)
                .addKeyValue("reason", reason)
                .addKeyValue("mode", mode)
                .log("Stopping all workflow executions"))
        .doOnSuccess(stoppedIds ->
            log.atDebug()
                .addKeyValue("sessionId", sessionId)
                .addKeyValue("workflowId", workflowId)
                .addKeyValue("count", stoppedIds.size())
                .log("All workflow stop commands executed"))
        .doOnError(err ->
            log.atError()
                .setCause(err)
                .addKeyValue("sessionId", sessionId)
                .addKeyValue("workflowId", workflowId)
                .log("Failed to stop workflow executions"));
  }

  @Override
  public Mono<String> stopExecution(
      final String executionId, final String reason, final StopMode mode) {
    return Mono.defer(() ->
            executionControlStore
                .findByExecutionId(executionId)
                .map(control ->
                    executeCommand(
                            ControlDispatch.buildCommand(
                                new StopWorkflowCommand(control.executionId(), reason, mode)))
                        .thenReturn(control.executionId()))
                .orElseGet(() ->
                    queries
                        .finishOrphan(executionId)
                        // it changes how the run ended: the audit must say who and why
                        .flatMap(id ->
                            recordAdminAction(
                                    "StopWorkflowCommand",
                                    id,
                                    true,
                                    "ended a run nothing executes: " + reason)
                                .thenReturn(id))))
        .doOnSubscribe(_ ->
            log.atDebug()
                .addKeyValue("executionId", executionId)
                .addKeyValue("reason", reason)
                .addKeyValue("mode", mode)
                .log("Stopping specific execution"))
        .doOnSuccess(stoppedId ->
            log.atDebug()
                .addKeyValue("executionId", stoppedId)
                .log("Execution stop command executed"))
        .doOnError(err ->
            log.atError()
                .setCause(err)
                .addKeyValue("executionId", executionId)
                .log("Failed to stop execution"));
  }

  @Override
  public Mono<String> retryNode(final String executionId, final String nodeId) {
    return Mono.defer(() -> {
      final WorkflowProgress progress = taskTracker.getProgressByExecutionId(executionId);
      if (progress == null) {
        return Mono.error(new NotFoundException("Execution not found: " + executionId));
      }
      final RunStatus status =
          progress.tasks().stream()
              .filter(task -> task.nodeId().equals(nodeId))
              .map(TaskProgress::status)
              .findFirst()
              .orElseThrow(() -> new NotFoundException("Node not found: " + nodeId));
      if (status != RunStatus.FAILED && status != RunStatus.TIMED_OUT) {
        return Mono.error(
            new IllegalArgumentException(
                "Node " + nodeId + " did not fail in " + executionId + " (status " + status + ")"));
      }
      return restartFromNode(executionId, nodeId);
    });
  }

  @Override
  public Mono<Void> recordAdminAction(
      final String command,
      final String target,
      final boolean applied,
      @Nullable final String reason) {
    return Mono.deferContextual(context -> {
      final String actor = context.getOrDefault(ControlActor.CONTEXT_KEY, null);
      ControlAudit.record(
          executionLog,
          auditSink,
          new AuditRecord(
              applied,
              target,
              command,
              actor,
              reason,
              Instant.now(),
              ControlAudit.channel(context)));
      return Mono.empty();
    });
  }

  /**
   * Ends a live run at once, with no supervisor review and no command queue: for a server that is
   * no longer the leader, where a refused or queued stop would leave the run executing next to the
   * run the new leader resumes. Completing the safe-stop sink ends restarted and resumed runs too.
   *
   * @param executionId the run
   * @param reason why, for the audit record
   */
  public void killLocally(final String executionId, final String reason) {
    final ExecutionControl control =
        executionControlStore.findByExecutionId(executionId).orElse(null);
    if (control == null) {
      return;
    }
    executionControlStore.remove(executionId);
    control.kill();
    ControlAudit.record(
        executionLog,
        auditSink,
        new AuditRecord(
            true,
            executionId,
            "StopWorkflowCommand",
            "system",
            reason,
            Instant.now(),
            ControlActor.Channel.SYSTEM.name()));
  }

  /**
   * Cancels the runs that are still going when the application shuts down. The scheduler has
   * already waited for them (its shutdown timeout); what is left would otherwise be abandoned
   * running.
   */
  @PreDestroy
  public void cancelRunningExecutions() {
    starter.cancelAll();
  }

  @Override
  public Mono<SchedulerLimits> limits() {
    return Mono.fromSupplier(executionScheduler::limits);
  }

  @Override
  public Mono<Void> changeLimits(final int maxConcurrent, final int maxPerWorkflow) {
    if (maxConcurrent < 0 || maxPerWorkflow < 0) {
      // a negative number is not "unlimited": 0 is
      return Mono.error(
          new IllegalArgumentException("Limits cannot be negative; use 0 for no limit"));
    }
    final String name = "SetLimits(" + maxConcurrent + ", " + maxPerWorkflow + ")";
    return reviewedAndLogged(
        new ExecutionControlCommand.SetLimitsCommand(maxConcurrent, maxPerWorkflow),
        name,
        () -> {
          // one change at a time, so the log ends in the order the limits were applied
          limitsLock.lock();
          try {
            executionScheduler.setLimits(maxConcurrent, maxPerWorkflow);
            executionLog.append(ExecutionLogEvent.limitsChanged(maxConcurrent, maxPerWorkflow));
          } finally {
            limitsLock.unlock();
          }
          log.atInfo()
              .addKeyValue("maxConcurrent", maxConcurrent)
              .addKeyValue("maxPerWorkflow", maxPerWorkflow)
              .log("Execution limits changed");
        });
  }

  @Override
  public Mono<Void> changePriority(final String executionId, final int priority) {
    return reviewedAndLogged(
        new ExecutionControlCommand.SetPriorityCommand(executionId, priority),
        "SetPriority(" + priority + ")",
        () -> {
          if (!executionScheduler.changePriority(executionId, priority)) {
            throw new IllegalArgumentException(
                "Execution " + executionId + " is not waiting for a slot");
          }
        });
  }

  @Override
  public <T> Mono<T> reviewedAdmin(
      final ExecutionControlCommand command,
      final String name,
      final java.util.function.Supplier<Mono<T>> action) {
    return Mono.deferContextual(context -> {
      final String actor = context.getOrDefault(ControlActor.CONTEXT_KEY, null);
      final String channel = ControlAudit.channel(context);
      final Mono<Void> review =
          reviewer == null ? Mono.empty() : reviewer.review(request(command, actor));
      return review
          .then(Mono.defer(action))
          .doOnSuccess(_ ->
              ControlAudit.record(
                  executionLog,
                  auditSink,
                  new AuditRecord(
                      true, command.executionId(), name, actor, null, Instant.now(), channel)))
          .doOnError(error ->
              ControlAudit.record(
                  executionLog,
                  auditSink,
                  new AuditRecord(
                      false,
                      command.executionId(),
                      name,
                      actor,
                      error.getMessage(),
                      Instant.now(),
                      channel)));
    });
  }

  /** The review request for a command, with the session and workflow of its live run if any. */
  private ControlRequest request(final ExecutionControlCommand command, final String actor) {
    return executionControlStore
        .findByExecutionId(command.executionId())
        .map(run -> new ControlRequest(command, actor, run.sessionId(), run.workflowId()))
        .orElseGet(() -> new ControlRequest(command, actor, null, null));
  }

  /**
   * Asks the supervisors, applies a command that has no run queue and records the outcome in the
   * execution log with the actor, like the commands that go through the dispatcher.
   */
  private Mono<Void> reviewedAndLogged(
      final ExecutionControlCommand command, final String name, final Runnable apply) {
    return reviewedAndLogged(command, name, Mono.<Void>fromRunnable(apply));
  }

  private <T> Mono<T> reviewedAndLogged(
      final ExecutionControlCommand command, final String name, final Mono<T> apply) {
    return Mono.deferContextual(context -> {
      final String actor = context.getOrDefault(ControlActor.CONTEXT_KEY, null);
      final Mono<Void> review =
          reviewer == null ? Mono.empty() : reviewer.review(request(command, actor));
      return review
          .then(apply)
          .doOnSuccess(_ ->
              ControlAudit.record(
                  executionLog,
                  auditSink,
                  new AuditRecord(
                      true,
                      command.executionId(),
                      name,
                      actor,
                      null,
                      Instant.now(),
                      ControlAudit.channel(context))))
          .doOnError(error ->
              ControlAudit.record(
                  executionLog,
                  auditSink,
                  new AuditRecord(
                      false,
                      command.executionId(),
                      name,
                      actor,
                      error.getMessage(),
                      Instant.now(),
                      ControlAudit.channel(context))));
    });
  }

  /**
   * Passes every audit record on to a sink, besides the execution log.
   *
   * @param sink the sink, if the application has one
   */
  @Autowired(required = false)
  public void setAuditSink(final AuditSink sink) {
    this.auditSink = sink;
  }

  /**
   * Lets starts claim their workflow's concurrency key; without it no start claims one.
   *
   * @param keys resolves the key of a start
   */
  @Autowired(required = false)
  public void setAdmissionKeys(final com.infenia.yukta.service.runtime.AdmissionKeys keys) {
    starter.setAdmissionKeys(keys);
  }

  /**
   * Shares the server's launcher, so shutdown and leadership loss cancel restarted and resumed runs
   * as well as the starts made here.
   *
   * @param launcher the launcher
   */
  @Autowired(required = false)
  public void setRunLauncher(final com.infenia.yukta.service.runtime.RunLauncher launcher) {
    starter.setLauncher(launcher);
  }

  /**
   * Lets supervisors refuse limit and priority changes; without one they are applied unreviewed.
   *
   * @param controlReviewer the reviewer, if supervisors are enabled
   */
  @Autowired(required = false)
  public void setReviewer(final ControlReviewer controlReviewer) {
    this.reviewer = controlReviewer;
  }

  @Override
  public Mono<Void> pauseNode(final String executionId, final String nodeId) {
    return nodes.pauseNode(executionId, nodeId);
  }

  @Override
  public Mono<Void> resumeNode(final String executionId, final String nodeId) {
    return nodes.resumeNode(executionId, nodeId);
  }

  @Override
  public Mono<Void> stopNode(
      final String executionId, final String nodeId, final boolean immediate, final String reason) {
    return nodes.stopNode(executionId, nodeId, immediate, reason);
  }

  @Override
  @SuppressWarnings("PMD.UseObjectForClearerAPI")
  public Mono<Void> addBreakpoint(
      final String executionId, final String nodeId, final String field, final String equalsValue) {
    return nodes.addBreakpoint(executionId, nodeId, field, equalsValue);
  }

  @Override
  @SuppressWarnings("PMD.UseObjectForClearerAPI")
  public Mono<Void> answerInput(
      final String executionId,
      final String requestId,
      @Nullable final Long expectedVersion,
      final String decision,
      @Nullable final String text,
      @Nullable final Map<String, Object> data,
      @Nullable final String rationale,
      @Nullable final Double confidence) {
    return nodes.answerInput(
        new AnswerInputCommand(
            executionId, requestId, expectedVersion, decision, text, data, rationale, confidence));
  }

  @Override
  @SuppressWarnings("PMD.UseObjectForClearerAPI")
  public Mono<Void> agentMessage(
      final String executionId,
      final String nodeId,
      final String conversationId,
      final String text,
      final boolean interrupt) {
    return nodes.agentCommand(
        new ExecutionControlCommand.AgentMessageCommand(
            executionId, nodeId, conversationId, text, interrupt));
  }

  @Override
  public Mono<Void> agentInterrupt(
      final String executionId, final String nodeId, final String conversationId) {
    return nodes.agentCommand(
        new ExecutionControlCommand.AgentInterruptCommand(executionId, nodeId, conversationId));
  }

  @Override
  @SuppressWarnings("PMD.UseObjectForClearerAPI")
  public Mono<Void> agentEnd(
      final String executionId,
      final String nodeId,
      final String conversationId,
      @Nullable final String outcome,
      @Nullable final String reason) {
    return nodes.agentCommand(
        new ExecutionControlCommand.AgentEndCommand(
            executionId, nodeId, conversationId, outcome, reason));
  }

  @Override
  @SuppressWarnings("PMD.UseObjectForClearerAPI")
  public Mono<Void> escalateInput(
      final String executionId,
      final String requestId,
      final String reason,
      @Nullable final String advice) {
    return nodes.escalateInput(new EscalateInputCommand(executionId, requestId, reason, advice));
  }

  @Override
  public Mono<Void> clearBreakpoint(final String executionId, final String nodeId) {
    return nodes.clearBreakpoint(executionId, nodeId);
  }

  @Override
  public Mono<Void> skipNode(final String executionId, final String nodeId, final boolean skip) {
    return nodes.skipNode(executionId, nodeId, skip);
  }

  @Override
  public Mono<Void> enableStepMode(final String executionId, final String nodeId) {
    return nodes.enableStepMode(executionId, nodeId);
  }

  @Override
  public Mono<Void> disableStepMode(final String executionId, final String nodeId) {
    return nodes.disableStepMode(executionId, nodeId);
  }

  @Override
  public Mono<Void> stepNode(final String executionId, final String nodeId) {
    return nodes.stepNode(executionId, nodeId);
  }

  @Override
  public Mono<String> restartWorkflow(final String executionId) {
    return restarts.restartWorkflow(executionId);
  }

  @Override
  public Mono<String> restartFromNode(final String executionId, final String fromNodeId) {
    return restarts.restartFromNode(executionId, fromNodeId);
  }

  @Override
  public Flux<WorkflowProgress> watchExecution(
      final String executionId, final boolean includeHistory) {
    return queries.watchExecution(executionId, includeHistory);
  }

  @Override
  public WorkflowProgress getProgress(final String sessionId, final String executionId) {
    return queries.getProgress(sessionId, executionId);
  }

  @Override
  public WorkflowProgress getCurrentProgress(final String executionId) {
    return queries.getCurrentProgress(executionId);
  }

  @Override
  public Mono<List<WorkflowExecutionSummary>> getHistory(final String sessionId) {
    return queries.getHistory(sessionId);
  }

  @Override
  public Mono<List<WorkflowExecutionSummary>> getHistory(
      final String sessionId, final String workflowId) {
    return queries.getHistory(sessionId, workflowId);
  }

  @Override
  public void completeRestartSuccess(final String newExecutionId) {
    restarts.completeRestartSuccess(newExecutionId);
  }

  @Override
  public void completeRestartFailure(final String newExecutionId, final Throwable error) {
    restarts.completeRestartFailure(newExecutionId, error);
  }
}
