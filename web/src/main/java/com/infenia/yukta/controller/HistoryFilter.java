// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.plugin.control.RunStatus;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Narrows a session's history: every field that is set must match.
 *
 * @param workflowId only runs of this workflow
 * @param status only runs with this status (comma separated, not case sensitive); an unknown name
 *     is refused
 * @param text only runs whose execution id contains this text (not case sensitive)
 * @param since only runs that started at or after this time
 * @param until only runs that started at or before this time
 */
public record HistoryFilter(
    @Nullable String workflowId,
    @Nullable String status,
    @Nullable String text,
    @Nullable Instant since,
    @Nullable Instant until) {

  /**
   * Whether a run passes the filter.
   *
   * @param run the run
   * @return true if every field that is set matches
   */
  public boolean matches(final WorkflowExecutionSummary run) {
    return (workflowId == null || workflowId.equals(run.workflowId()))
        && (status == null || hasStatus(run))
        && (text == null
            || run.executionId().toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT)))
        && (since == null || (run.startTime() != null && !run.startTime().isBefore(since)))
        && (until == null || (run.startTime() != null && !run.startTime().isAfter(until)));
  }

  /** Status may list several values, comma separated. */
  private boolean hasStatus(final WorkflowExecutionSummary run) {
    return Arrays.stream(status.split(",")).anyMatch(s -> RunStatus.named(s) == run.status());
  }

  /**
   * The same filter without the text, for callers that match the text themselves.
   *
   * @return a filter that ignores text
   */
  public HistoryFilter withoutText() {
    return new HistoryFilter(workflowId, status, null, since, until);
  }
}
