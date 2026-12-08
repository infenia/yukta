// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.provider;

import com.infenia.yukta.mcp.dto.ControlActionResult;
import com.infenia.yukta.mcp.dto.NodeControlAction;
import com.infenia.yukta.mcp.dto.SchedulerLimitsResult;
import com.infenia.yukta.mcp.dto.WorkflowControlAction;
import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.plugin.control.StopMode;
import com.infenia.yukta.service.control.SupervisedControl;
import com.infenia.yukta.service.control.TreeControl;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import com.infenia.yukta.service.review.ControlAwaitingApprovalException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Mirrors the session-ownership semantics of the web layer: an execution that does not exist and an
 * execution owned by another session both surface the same "Execution not found" error.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@SuppressWarnings({"PMD.UseObjectForClearerAPI", "PMD.TooManyMethods", "PMD.GodClass"})
public class WorkflowControlProvider {

  /** Reason recorded for stop actions when the caller does not provide one. */
  private static final String DEFAULT_REASON = "Requested via MCP";

  /** Appended to a signal result: the tool returns when the command is sent, not when done. */
  private static final String CONFIRM =
      " The effect is asynchronous: confirm it with get_execution_status.";

  /** Gateway for workflow control operations. */
  private final ControlBusGateway controlBus;

  /** Applies the commands. */
  private final SupervisedControl control;

  /** Applies a command to a whole tree of runs. */
  private final TreeControl treeControl;

  /** Knows the runs of a tree. */
  private final TaskTrackerService tracker;

  /**
   * Execute a workflow-level control action.
   *
   * @param sessionId the session that owns the execution
   * @param action the control action to execute
   * @param executionId the target execution (required for all actions except {@code STOP_ALL})
   * @param workflowId the target workflow (required for {@code STOP_ALL})
   * @param fromNodeId the node to restart from (required for {@code RESTART_FROM_NODE})
   * @param reason optional reason recorded with stop actions
   * @return Mono containing the action result
   */
  public Mono<ControlActionResult> controlWorkflow(
      final String sessionId,
      final WorkflowControlAction action,
      final String executionId,
      final String workflowId,
      final String fromNodeId,
      final String reason) {
    return controlWorkflow(
        sessionId, action, executionId, workflowId, fromNodeId, reason, false, null);
  }

  /**
   * Execute a workflow-level control action, for PAUSE, RESUME and STOP optionally on the whole
   * tree of runs below the execution.
   *
   * @param sessionId the session that owns the execution
   * @param action the control action to execute
   * @param executionId the target execution (required for all actions except {@code STOP_ALL})
   * @param workflowId the target workflow (required for {@code STOP_ALL})
   * @param fromNodeId the node to restart from (required for {@code RESTART_FROM_NODE})
   * @param reason optional reason recorded with stop actions
   * @param tree whether PAUSE, RESUME and STOP also reach the runs the execution started
   * @return Mono containing the action result
   */
  public Mono<ControlActionResult> controlWorkflow(
      final String sessionId,
      final WorkflowControlAction action,
      final String executionId,
      final String workflowId,
      final String fromNodeId,
      final String reason,
      final boolean tree) {
    return controlWorkflow(
        sessionId, action, executionId, workflowId, fromNodeId, reason, tree, null);
  }

  /**
   * Execute a workflow-level control action with a stop mode.
   *
   * @param sessionId the session that owns the execution
   * @param action the control action to execute
   * @param executionId the target execution (required for all actions except {@code STOP_ALL})
   * @param workflowId the target workflow (required for {@code STOP_ALL})
   * @param fromNodeId the node to restart from (required for {@code RESTART_FROM_NODE})
   * @param reason optional reason recorded with stop actions
   * @param tree whether PAUSE, RESUME and STOP also reach the runs the execution started
   * @param mode for STOP and STOP_ALL: DRAIN, CANCEL or KILL; null means DRAIN
   * @return Mono containing the action result
   */
  public Mono<ControlActionResult> controlWorkflow(
      final String sessionId,
      final WorkflowControlAction action,
      final String executionId,
      final String workflowId,
      final String fromNodeId,
      final String reason,
      final boolean tree,
      final StopMode mode) {
    final StopMode stopMode = mode == null ? StopMode.DRAIN : mode;
    if (action == WorkflowControlAction.STOP_ALL) {
      return stopAllExecutions(sessionId, workflowId, reason, stopMode);
    }
    if (executionId == null || executionId.isBlank()) {
      return Mono.error(
          new IllegalArgumentException("executionId is required for action " + action + "."));
    }
    if (action == WorkflowControlAction.RESTART_FROM_NODE
        && (fromNodeId == null || fromNodeId.isBlank())) {
      return Mono.error(
          new IllegalArgumentException("fromNodeId is required for action RESTART_FROM_NODE."));
    }
    return ExecutionOwnership.require(controlBus, sessionId, executionId)
        .flatMap(ignored ->
            executeWorkflowAction(action, executionId, fromNodeId, reason, tree, stopMode))
        .onErrorResume(
            ControlAwaitingApprovalException.class,
            held -> Mono.just(ControlActionResult.held(action.name(), null, held)));
  }

  /**
   * The execution limits in force and the slots in use.
   *
   * @return Mono containing the snapshot
   */
  public Mono<SchedulerLimitsResult> getSchedulerLimits() {
    return controlBus
        .limits()
        .map(limits ->
            new SchedulerLimitsResult(
                limits.maxConcurrent(),
                limits.maxPerWorkflow(),
                limits.running(),
                limits.queued(),
                limits.queueCapacity()));
  }

  /**
   * Change the execution limits; raising one admits waiting starts at once.
   *
   * @param maxConcurrent most executions running at once, 0 for unlimited
   * @param maxPerWorkflow most executions of one workflow running at once, 0 for unlimited
   * @return Mono containing the limits after the change
   */
  @SuppressWarnings("PMD.LinguisticNaming") // the MCP tool name
  public Mono<SchedulerLimitsResult> setSchedulerLimits(
      final int maxConcurrent, final int maxPerWorkflow) {
    return control.changeLimits(maxConcurrent, maxPerWorkflow).then(getSchedulerLimits());
  }

  /**
   * The tree of runs below an execution.
   *
   * @param sessionId the session that owns the execution
   * @param executionId the run at the top
   * @return the run and every run it started as a sub-workflow, at any depth, oldest first
   */
  public Mono<List<WorkflowExecutionSummary>> getExecutionTree(
      final String sessionId, final String executionId) {
    return ExecutionOwnership.require(controlBus, sessionId, executionId)
        .map(ignored -> tracker.getTree(executionId));
  }

  /**
   * Execute a node-level control action.
   *
   * @param sessionId the session that owns the execution
   * @param executionId the target execution
   * @param nodeId the target node
   * @param action the control action to execute
   * @param immediate whether a {@code STOP} action interrupts the node immediately
   * @param reason optional reason recorded with stop actions
   * @return Mono containing the action result
   */
  public Mono<ControlActionResult> controlNode(
      final String sessionId,
      final String executionId,
      final String nodeId,
      final NodeControlAction action,
      final Boolean immediate,
      final String reason) {
    if (executionId == null || executionId.isBlank()) {
      return Mono.error(
          new IllegalArgumentException("executionId is required for action " + action + "."));
    }
    if (nodeId == null || nodeId.isBlank()) {
      return Mono.error(
          new IllegalArgumentException("nodeId is required for action " + action + "."));
    }
    return ExecutionOwnership.require(controlBus, sessionId, executionId)
        .flatMap(ignored ->
            action == NodeControlAction.RETRY
                ? control
                    .retryNode(executionId, nodeId)
                    .map(newId ->
                        new ControlActionResult(
                            action.name(),
                            executionId,
                            nodeId,
                            List.of(newId),
                            "Retried from node " + nodeId + " as execution " + newId + "."))
                : executeNodeAction(action, executionId, nodeId, immediate, reason)
                    .thenReturn(
                        new ControlActionResult(
                            action.name(),
                            executionId,
                            nodeId,
                            List.of(),
                            action + " signal sent to node " + nodeId + "." + CONFIRM)))
        .onErrorResume(
            ControlAwaitingApprovalException.class,
            held -> Mono.just(ControlActionResult.held(action.name(), nodeId, held)));
  }

  /**
   * Pause a node when a payload field has a given value.
   *
   * @param sessionId the session that owns the execution
   * @param executionId the target execution
   * @param nodeId the target node
   * @param field the field to compare, for example {@code payload.status}
   * @param equalsValue the value that triggers the breakpoint
   * @return Mono containing the action result
   */
  public Mono<ControlActionResult> addBreakpoint(
      final String sessionId,
      final String executionId,
      final String nodeId,
      final String field,
      final String equalsValue) {
    if (executionId == null
        || executionId.isBlank()
        || nodeId == null
        || nodeId.isBlank()
        || field == null
        || field.isBlank()
        || equalsValue == null) {
      return Mono.error(
          new IllegalArgumentException(
              "executionId, nodeId, field and equalsValue are required to set a breakpoint."));
    }
    return ExecutionOwnership.require(controlBus, sessionId, executionId)
        .flatMap(ignored ->
            control
                .addBreakpoint(executionId, nodeId, field, equalsValue)
                .thenReturn(
                    new ControlActionResult(
                        "BREAKPOINT_SET",
                        executionId,
                        nodeId,
                        List.of(),
                        "Breakpoint set on node " + nodeId + ".")))
        .onErrorResume(
            ControlAwaitingApprovalException.class,
            held -> Mono.just(ControlActionResult.held("BREAKPOINT_SET", nodeId, held)));
  }

  private Mono<ControlActionResult> stopAllExecutions(
      final String sessionId, final String workflowId, final String reason, final StopMode mode) {
    if (workflowId == null || workflowId.isBlank()) {
      return Mono.error(
          new IllegalArgumentException("workflowId is required for action STOP_ALL."));
    }
    return control
        .stopWorkflow(sessionId, workflowId, reasonOrDefault(reason), mode)
        .map(stopped ->
            new ControlActionResult(
                WorkflowControlAction.STOP_ALL.name(),
                null,
                null,
                stopped,
                "Stop signal sent to "
                    + stopped.size()
                    + " execution(s) of workflow "
                    + workflowId
                    + "."
                    + CONFIRM))
        .onErrorResume(
            ControlAwaitingApprovalException.class,
            held ->
                Mono.just(
                    ControlActionResult.held(WorkflowControlAction.STOP_ALL.name(), null, held)));
  }

  private Mono<ControlActionResult> executeWorkflowAction(
      final WorkflowControlAction action,
      final String executionId,
      final String fromNodeId,
      final String reason,
      final boolean tree,
      final StopMode mode) {
    final String scope = tree ? " (with the runs below it)" : "";
    return switch (action) {
      case RESUME ->
          treeControl
              .apply(executionId, tree, control::resumeWorkflow)
              .thenReturn(
                  result(
                      action,
                      executionId,
                      List.of(),
                      "Resume signal sent" + scope + "." + CONFIRM));
      case STOP ->
          treeControl
              .apply(
                  executionId, tree, id -> control.stopExecution(id, reasonOrDefault(reason), mode))
              .thenReturn(
                  result(
                      action,
                      executionId,
                      List.of(executionId),
                      "Stop signal sent" + scope + "." + CONFIRM));
      case RESTART ->
          control
              .restartWorkflow(executionId)
              .map(newId ->
                  result(
                      action,
                      executionId,
                      List.of(newId),
                      "Restarted as execution " + newId + "."));
      case RESTART_FROM_NODE ->
          control
              .restartFromNode(executionId, fromNodeId)
              .map(newId ->
                  result(
                      action,
                      executionId,
                      List.of(newId),
                      "Restarted from node " + fromNodeId + " as execution " + newId + "."));
      case RECOVER ->
          control
              .recover(executionId)
              .map(newId ->
                  result(
                      action,
                      executionId,
                      List.of(newId),
                      "Recovered as execution " + newId + "."));
      // STOP_ALL is dispatched before the ownership check; PAUSE is the remaining action.
      default ->
          treeControl
              .apply(executionId, tree, control::pauseWorkflow)
              .thenReturn(
                  result(
                      action, executionId, List.of(), "Pause signal sent" + scope + "." + CONFIRM));
    };
  }

  private Mono<Void> executeNodeAction(
      final NodeControlAction action,
      final String executionId,
      final String nodeId,
      final Boolean immediate,
      final String reason) {
    return switch (action) {
      case PAUSE -> control.pauseNode(executionId, nodeId);
      case RESUME -> control.resumeNode(executionId, nodeId);
      case STOP ->
          control.stopNode(
              executionId, nodeId, Boolean.TRUE.equals(immediate), reasonOrDefault(reason));
      case STEP -> control.stepNode(executionId, nodeId);
      case STEP_ENABLE -> control.enableStepMode(executionId, nodeId);
      case STEP_DISABLE -> control.disableStepMode(executionId, nodeId);
      default -> executeOtherNodeAction(action, executionId, nodeId);
    };
  }

  private Mono<Void> executeOtherNodeAction(
      final NodeControlAction action, final String executionId, final String nodeId) {
    return switch (action) {
      case SKIP -> control.skipNode(executionId, nodeId, true);
      case UNSKIP -> control.skipNode(executionId, nodeId, false);
      case BREAKPOINT_CLEAR -> control.clearBreakpoint(executionId, nodeId);
      // RETRY is answered before this point because it creates a new execution.
      default -> Mono.error(new IllegalStateException(action + " is not a signal"));
    };
  }

  private ControlActionResult result(
      final WorkflowControlAction action,
      final String executionId,
      final List<String> resultIds,
      final String message) {
    return new ControlActionResult(action.name(), executionId, null, resultIds, message);
  }

  private String reasonOrDefault(final String reason) {
    return reason == null || reason.isBlank() ? DEFAULT_REASON : reason;
  }
}
