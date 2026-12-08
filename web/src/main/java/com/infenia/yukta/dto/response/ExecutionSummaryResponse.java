// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.plugin.control.TaskStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One run in a list.
 *
 * @param executionId the run
 * @param workflowId its workflow
 * @param status its status
 * @param startTime when it started
 * @param endTime when it ended, or null while it runs
 * @param parentExecutionId the run that started it as a sub-workflow, or null
 * @param rootExecutionId the top of its tree of runs
 * @param restartOf the run it restarts, or null
 * @param nodes how far it got, or null when not known
 * @param initiator who or what started it, or null when not known
 */
@Schema(description = "One run in a list")
public record ExecutionSummaryResponse(
    String executionId,
    String workflowId,
    TaskStatus status,
    @Schema(description = "When it started, in UTC") Instant startTime,
    @Schema(description = "When it ended, in UTC; null while it runs", nullable = true)
        @Nullable Instant endTime,
    @Schema(description = "The run that started this one as a sub-workflow", nullable = true)
        @Nullable String parentExecutionId,
    @Schema(
            description = "The top of this run's tree of runs (itself when it has no parent)",
            nullable = true)
        @Nullable String rootExecutionId,
    @Schema(description = "The run this one restarts", nullable = true) @Nullable String restartOf,
    @Schema(description = "How far the run got through its nodes", nullable = true)
        @Nullable Nodes nodes,
    @Schema(description = "Who or what started the run", nullable = true)
        @Nullable String initiator) {

  /**
   * How far a run got through its nodes.
   *
   * @param done nodes in a final state
   * @param total nodes in the run
   * @param failed the first node that failed, or null
   */
  @Schema(description = "How far a run got through its nodes")
  public record Nodes(
      int done,
      int total,
      @Schema(description = "The first node that failed", nullable = true)
          @Nullable String failed) {

    /**
     * Maps the core type.
     *
     * @param nodes the progress, or null
     * @return its wire form, or null
     */
    public static @Nullable Nodes from(final WorkflowExecutionSummary.@Nullable Nodes nodes) {
      return nodes == null ? null : new Nodes(nodes.done(), nodes.total(), nodes.failed());
    }
  }

  /**
   * Maps the core type.
   *
   * @param run the run
   * @return its wire form
   */
  public static ExecutionSummaryResponse from(final WorkflowExecutionSummary run) {
    return new ExecutionSummaryResponse(
        run.executionId(),
        run.workflowId(),
        run.status(),
        run.startTime(),
        run.endTime(),
        run.parentExecutionId(),
        run.rootExecutionId(),
        run.restartOf(),
        Nodes.from(run.nodes()),
        run.initiator());
  }
}
