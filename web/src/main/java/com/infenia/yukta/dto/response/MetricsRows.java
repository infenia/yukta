// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import com.infenia.yukta.service.metrics.RunAnalytics;
import java.util.List;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/** The rows of the metrics endpoints. */
@UtilityClass
@SuppressWarnings("PMD.MissingStaticMethodInNonInstantiatableClass") // it holds the records
public class MetricsRows {

  /**
   * A control command, for marking charts.
   *
   * @param timeEpochMs epoch milliseconds
   * @param executionId the run it addressed
   * @param sessionId its session, or null
   * @param workflowId its workflow, or null
   * @param command the command name
   * @param actor who sent it, or null for the API
   * @param applied true if applied, false if rejected
   * @param reason why it was rejected, or null
   */
  public record Annotation(
      long timeEpochMs,
      String executionId,
      String sessionId,
      String workflowId,
      String command,
      String actor,
      boolean applied,
      String reason) {

    /**
     * Maps the core type.
     *
     * @param row the row
     * @return its wire form
     */
    public static Annotation from(final RunAnalytics.Annotation row) {
      return new Annotation(
          row.time(),
          row.executionId(),
          row.sessionId(),
          row.workflowId(),
          row.command(),
          row.actor(),
          row.applied(),
          row.reason());
    }
  }

  /**
   * One minute of the run heat strip.
   *
   * @param timeEpochMs epoch milliseconds of the minute
   * @param runs runs that ended in it
   * @param failed how many of them failed
   * @param failedRuns ids of some of the failed runs, so a click can open one
   */
  public record HeatCell(long timeEpochMs, int runs, int failed, List<String> failedRuns) {

    /** Keeps an immutable copy of the ids. */
    public HeatCell {
      failedRuns = List.copyOf(failedRuns);
    }

    /**
     * Maps the core type.
     *
     * @param row the row
     * @return its wire form
     */
    public static HeatCell from(final RunAnalytics.HeatCell row) {
      return new HeatCell(row.time(), row.runs(), row.failed(), row.failedRuns());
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
  public record ModuleRow(String module, long executions, long failures, double avgMs) {

    /**
     * Maps the core type.
     *
     * @param row the row
     * @return its wire form
     */
    public static ModuleRow from(final RunAnalytics.ModuleRow row) {
      return new ModuleRow(row.module(), row.executions(), row.failures(), row.avgMs());
    }
  }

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
      String lastExecutionId) {

    /**
     * Maps the core type.
     *
     * @param row the row
     * @return its wire form
     */
    public static NodeRow from(final RunAnalytics.NodeRow row) {
      return new NodeRow(
          row.sessionId(),
          row.workflowId(),
          row.nodeId(),
          row.module(),
          row.runs(),
          row.failures(),
          row.p50Ms(),
          row.p95Ms(),
          row.lastExecutionId());
    }
  }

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
      String workflowId, long runs, long failures, double p50Ms, double p95Ms) {

    /**
     * Maps the core type.
     *
     * @param row the row
     * @return its wire form
     */
    public static WorkflowRow from(final RunAnalytics.WorkflowRow row) {
      return new WorkflowRow(
          row.workflowId(), row.runs(), row.failures(), row.p50Ms(), row.p95Ms());
    }
  }

  /**
   * A run in progress.
   *
   * @param executionId the run
   * @param sessionId its session
   * @param workflowId its workflow
   * @param startedAtEpochMs epoch milliseconds
   * @param elapsedMs time since it started
   * @param nodesDone nodes that ended
   * @param nodesSeen nodes that have started or ended
   * @param p95Ms the workflow's usual p95 duration over the last day, or null when unknown
   * @param paused whether the last pause or resume command applied to it was a pause
   * @param currentNodes the nodes that have started and not ended, by id
   * @param nodesTotal nodes in the run's graph, or null when unknown
   */
  public record LiveRun(
      String executionId,
      String sessionId,
      String workflowId,
      long startedAtEpochMs,
      long elapsedMs,
      int nodesDone,
      int nodesSeen,
      @Nullable Double p95Ms,
      boolean paused,
      List<String> currentNodes,
      @Nullable Integer nodesTotal) {

    /** Keeps an immutable copy of the node ids. */
    public LiveRun {
      currentNodes = List.copyOf(currentNodes);
    }

    /**
     * Maps the core type.
     *
     * @param row the row
     * @param total nodes in the run's graph, or null when unknown
     * @return its wire form
     */
    public static LiveRun from(final RunAnalytics.LiveRun row, final @Nullable Integer total) {
      return new LiveRun(
          row.executionId(),
          row.sessionId(),
          row.workflowId(),
          row.startedAt(),
          row.elapsedMs(),
          row.nodesDone(),
          row.nodesSeen(),
          row.p95Ms(),
          row.paused(),
          row.currentNodes(),
          total);
    }
  }
}
