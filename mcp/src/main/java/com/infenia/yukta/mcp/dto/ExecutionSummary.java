// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.plugin.control.TaskStatus;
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
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExecutionSummary(
    String executionId,
    String workflowId,
    TaskStatus status,
    Instant startTime,
    @Nullable Instant endTime,
    @Nullable String parentExecutionId,
    @Nullable String rootExecutionId,
    @Nullable String restartOf,
    @Nullable Nodes nodes,
    @Nullable String initiator) {

  /**
   * How far a run got through its nodes.
   *
   * @param done nodes in a final state
   * @param total nodes in the run
   * @param failed the first node that failed, or null
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Nodes(int done, int total, @Nullable String failed) {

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
  public static ExecutionSummary from(final WorkflowExecutionSummary run) {
    return new ExecutionSummary(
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
