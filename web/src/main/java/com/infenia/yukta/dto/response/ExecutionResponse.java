// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.infenia.yukta.model.execution.NodeControlState;
import com.infenia.yukta.model.execution.RunControlState;
import com.infenia.yukta.model.execution.TaskProgress;
import com.infenia.yukta.model.execution.WorkflowProgress;
import com.infenia.yukta.plugin.control.RunStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The state of a run and its nodes.
 *
 * @param executionId the run
 * @param sessionId its session
 * @param workflowId its workflow
 * @param status its status
 * @param tasks its nodes
 * @param startTime when it started
 * @param endTime when it ended, or null while it runs
 * @param controlState what an operator last did to the run, or null
 * @param definitionVersion the version of the workflow it runs, or null
 * @param parentExecutionId the run that started it as a sub-workflow, or null
 * @param rootExecutionId the top of its tree of runs, or null
 * @param restartOf the run it restarts, or null
 * @param traceId its trace, or null
 */
@Schema(description = "The state of a run and its nodes")
public record ExecutionResponse(
    String executionId,
    String sessionId,
    String workflowId,
    RunStatus status,
    List<Task> tasks,
    Instant startTime,
    @Schema(nullable = true) @Nullable Instant endTime,
    @Schema(nullable = true) @Nullable RunControlState controlState,
    @Schema(nullable = true) @Nullable String definitionVersion,
    @Schema(nullable = true) @Nullable String parentExecutionId,
    @Schema(nullable = true) @Nullable String rootExecutionId,
    @Schema(nullable = true) @Nullable String restartOf,
    @Schema(nullable = true) @Nullable String traceId) {

  /** Keeps an immutable copy of the nodes. */
  public ExecutionResponse {
    tasks = List.copyOf(tasks);
  }

  /**
   * The state of one node of a run.
   *
   * @param nodeId the node
   * @param module its plugin type
   * @param status its status
   * @param startTime when it started, or null
   * @param endTime when it ended, or null
   * @param metadata what the engine noted about it
   * @param breakpoint its breakpoint, left out when it has none
   * @param controlState what an operator last did to the node, left out when nothing
   */
  @Schema(name = "TaskProgress", description = "The state of one node of a run")
  public record Task(
      String nodeId,
      String module,
      RunStatus status,
      @Schema(nullable = true) @Nullable Instant startTime,
      @Schema(nullable = true) @Nullable Instant endTime,
      Map<String, Object> metadata,
      @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Breakpoint breakpoint,
      @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable NodeControlState controlState) {

    /** Keeps an immutable copy of the metadata. */
    public Task {
      metadata = Map.copyOf(metadata);
    }

    private static Task from(final TaskProgress task) {
      final TaskProgress.Breakpoint at = task.breakpoint();
      return new Task(
          task.nodeId(),
          task.module(),
          task.status(),
          task.startTime(),
          task.endTime(),
          task.metadata(),
          at == null ? null : new Breakpoint(at.field(), at.equals()),
          task.controlState());
    }
  }

  /**
   * Pauses the node when a field has a value.
   *
   * @param field the field
   * @param equals the value
   */
  public record Breakpoint(String field, String equals) {}

  /**
   * Maps the core type.
   *
   * @param run the run
   * @return its wire form
   */
  public static ExecutionResponse from(final WorkflowProgress run) {
    return new ExecutionResponse(
        run.executionId(),
        run.sessionId(),
        run.workflowId(),
        run.status(),
        run.tasks().stream().map(Task::from).toList(),
        run.startTime(),
        run.endTime(),
        run.controlState(),
        run.definitionVersion(),
        run.parentExecutionId(),
        run.rootExecutionId(),
        run.restartOf(),
        run.traceId());
  }
}
