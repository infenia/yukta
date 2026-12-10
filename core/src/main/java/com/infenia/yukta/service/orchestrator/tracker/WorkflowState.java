// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator.tracker;

import com.infenia.yukta.model.execution.NodeControlState;
import com.infenia.yukta.model.execution.RunControlState;
import com.infenia.yukta.model.execution.TaskProgress;
import com.infenia.yukta.plugin.control.RunStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Tracks the state of a workflow execution; written by the event thread, read by requests. */
@SuppressWarnings("PMD.AvoidUsingVolatile")
final class WorkflowState {
  /** The execution identifier. */
  /* default */ final String executionId;

  /** The session identifier. */
  /* default */ final String sessionId;

  /** The workflow identifier. */
  /* default */ final String workflowId;

  /** The current execution status. */
  /* default */ volatile RunStatus status;

  /** The latest operator control state, or null. */
  /* default */ volatile RunControlState controlState;

  /** The definition version (graph hash) this run uses, or null until recorded. */
  /* default */ volatile String definitionVersion;

  /** The run that started this one as a sub-workflow, or null. */
  /* default */ volatile String parentExecutionId;

  /** The top of this run's tree of runs (itself when it has no parent), or null until recorded. */
  /* default */ volatile String rootExecutionId;

  /** The run this one restarts, or null. */
  /* default */ volatile String restartOf;

  /** Trace id of the run's span when a tracer is configured, or null. */
  /* default */ volatile String traceId;

  /** Who or what started the run, or null when not known. */
  /* default */ volatile String initiator;

  /** Map of task progress by node ID. */
  /* default */ final Map<String, TaskProgress> taskMap;

  /** The start time of the execution. */
  /* default */ final Instant startTime;

  /** The end time of the execution. */
  /* default */ volatile Instant endTime;

  /* default */ WorkflowState(
      final String executionId,
      final String sessionId,
      final String workflowId,
      final RunStatus status,
      final List<String> nodeIds,
      final Instant startTime) {
    this.executionId = executionId;
    this.sessionId = sessionId;
    this.workflowId = workflowId;
    this.status = status;
    this.taskMap = Collections.synchronizedMap(new LinkedHashMap<>(nodeIds.size()));
    nodeIds.forEach(nodeId ->
        taskMap.put(
            nodeId,
            new TaskProgress(nodeId, "", RunStatus.PENDING, null, null, Collections.emptyMap())));
    this.startTime = startTime;
  }

  /**
   * Applies a node event.
   *
   * @return whether the node entered a terminal status with this event
   */
  /* default */ boolean updateTask(
      final String nodeId,
      final String module,
      final RunStatus status,
      final Map<String, Object> metadata) {
    final boolean[] ended = {false};
    taskMap.compute(
        nodeId,
        (_, old) -> {
          if (old == null) {
            return null;
          }
          // A node only moves forward: a late event never reopens an ended node or steps back,
          // though what it reports is still merged.
          final boolean moves = mayMoveTo(old.status(), status);
          ended[0] = moves && status.isTerminal() && !old.status().isTerminal();
          return createUpdatedTask(old, module, moves ? status : old.status(), metadata);
        });
    return ended[0];
  }

  /**
   * Gives every node that has not reached a terminal status its final one, once the run has ended,
   * and returns those nodes. A running node was cancelled; a node that never started was skipped
   * when the run succeeded, never reached when it failed, and cancelled otherwise.
   */
  /* default */ List<TaskProgress> finalizeTasks(final RunStatus runStatus) {
    final Instant now = Instant.now();
    final List<TaskProgress> finalized = new ArrayList<>();
    taskMap.replaceAll((_, task) -> {
      if (task.status().isTerminal()) {
        return task;
      }
      final RunStatus finalStatus = finalStatusFor(task.status(), runStatus);
      final TaskProgress done =
          new TaskProgress(
              task.nodeId(),
              task.module(),
              finalStatus,
              task.startTime(),
              now,
              task.metadata(),
              task.breakpoint(),
              task.controlState());
      finalized.add(done);
      return done;
    });
    return finalized;
  }

  @SuppressWarnings("PMD.CyclomaticComplexity") // every status listed, see rank
  private static RunStatus finalStatusFor(final RunStatus taskStatus, final RunStatus runStatus) {
    if (taskStatus != RunStatus.PENDING) {
      return RunStatus.CANCELLED;
    }
    // every status is listed, so a new one does not compile until it is placed here
    return switch (runStatus) {
      case SUCCEEDED -> RunStatus.SKIPPED;
      case FAILED, TIMED_OUT -> RunStatus.UPSTREAM_FAILED;
      case PENDING, QUEUED, RUNNING, CANCELLED, SKIPPED, UPSTREAM_FAILED, ABORTED ->
          RunStatus.CANCELLED;
    };
  }

  /* default */ Map<String, RunStatus> nodeStatuses() {
    final Map<String, RunStatus> statuses = new ConcurrentHashMap<>();
    taskMap.forEach((nodeId, task) -> statuses.put(nodeId, task.status()));
    return statuses;
  }

  /* default */ List<TaskProgress> getTasks() {
    return List.copyOf(taskMap.values());
  }

  /** Whether a node in status {@code current} may be reported as {@code next}. */
  /* default */ static boolean mayMoveTo(final RunStatus current, final RunStatus next) {
    return current == next || (!current.isTerminal() && rank(next) >= rank(current));
  }

  // each listed status counts as a branch; listing them all is what keeps a new one from
  // defaulting to an end
  @SuppressWarnings("PMD.CyclomaticComplexity")
  private static int rank(final RunStatus status) {
    // every status is listed: a new one must be ranked here, not taken for an end by default
    return switch (status) {
      case PENDING -> 0;
      case QUEUED -> 1;
      case RUNNING -> 2;
      case SUCCEEDED, FAILED, CANCELLED, TIMED_OUT, SKIPPED, UPSTREAM_FAILED, ABORTED -> 3;
    };
  }

  private TaskProgress createUpdatedTask(
      final TaskProgress current,
      final String module,
      final RunStatus status,
      final Map<String, Object> metadata) {
    final Instant taskStartTime = determineStartTime(current.startTime(), status);
    final Instant taskEndTime = determineEndTime(current.endTime(), status);
    final Map<String, Object> newMetadata = mergeMetadata(current.metadata(), metadata);

    return new TaskProgress(
        current.nodeId(),
        module,
        status,
        taskStartTime,
        taskEndTime,
        Map.copyOf(newMetadata),
        current.breakpoint(),
        current.controlState());
  }

  private Instant determineStartTime(final Instant current, final RunStatus status) {
    return (status == RunStatus.RUNNING && current == null) ? Instant.now() : current;
  }

  private Instant determineEndTime(final Instant current, final RunStatus status) {
    return (status.isTerminal() && current == null) ? Instant.now() : current;
  }

  private Map<String, Object> mergeMetadata(
      final Map<String, Object> current, final Map<String, Object> additional) {
    final Map<String, Object> merged = new ConcurrentHashMap<>(current);
    if (additional != null) {
      merged.putAll(additional);
    }
    return merged;
  }

  /* default */ void setBreakpoint(final String nodeId, final TaskProgress.Breakpoint breakpoint) {
    taskMap.computeIfPresent(nodeId, (_, task) -> task.withBreakpoint(breakpoint));
  }

  /* default */ void setNodeControlState(final String nodeId, final NodeControlState controlState) {
    taskMap.computeIfPresent(nodeId, (_, task) -> task.withControlState(controlState));
  }

  /* default */ void setStatus(final RunStatus status) {
    this.status = status;
  }

  /* default */ void setControlState(final RunControlState controlState) {
    this.controlState = controlState;
  }

  /* default */ void setEndTime(final Instant endTime) {
    this.endTime = endTime;
  }
}
