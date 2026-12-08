// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.dto.response.ExecutionSummaryResponse;
import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.model.api.Page;
import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.plugin.control.TaskStatus;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.session.SessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** Finds runs across all sessions. */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Execution Search API", description = "Find runs across sessions")
// Query parameters bind to this record, which AOT cannot see from the method signature.
@RegisterReflectionForBinding(HistoryFilter.class)
public class ExecutionSearchController {

  /** Runs returned when no limit is given. */
  private static final int DEFAULT_LIMIT = 100;

  /** The sessions. */
  private final SessionService sessions;

  /** The control bus, which knows the history of each session. */
  private final ControlBusGateway controlBus;

  /**
   * A run found by the search.
   *
   * @param sessionId the session it belongs to
   * @param executionId the run
   * @param workflowId the workflow
   * @param status the status
   * @param startTime when it started, if it did
   * @param endTime when it ended, if it did
   * @param nodes how far it got through its nodes, if known
   * @param initiator who or what started it, if known
   */
  public record Hit(
      String sessionId,
      String executionId,
      String workflowId,
      TaskStatus status,
      Instant startTime,
      Instant endTime,
      @Schema(nullable = true) ExecutionSummaryResponse.@Nullable Nodes nodes,
      @Schema(nullable = true) @Nullable String initiator) {}

  /**
   * How many runs are in each state that needs attention.
   *
   * @param running runs running now
   * @param queued runs waiting for an execution slot
   * @param failed runs with status FAILURE that started in the window
   */
  public record Counts(int running, int queued, int failed) {}

  /**
   * Find runs across all sessions, newest first.
   *
   * @param sessionId only this session
   * @param limit most runs returned (default 100, at most 1000)
   * @param cursor {@code nextCursor} of the previous page
   * @param includeInternal true to include the runs of internal sessions (supervisor workflows)
   * @param filter narrows the runs by workflow, status, text, and start range
   * @return the matching runs
   */
  @GetMapping("/executions")
  @Operation(
      summary = "Search runs across sessions",
      description =
          "Lists the runs of all sessions (or of sessionId), newest first, narrowed by workflowId,"
              + " status (one or several, comma separated), text (in the execution, workflow or"
              + " session id) and since/until (start time, ISO date-time). Paged with limit"
              + " and cursor; total is the number of matching runs. The history of each"
              + " session is bounded by "
              + "yukta.execution-log.retained-runs.")
  public Mono<ApiResponse<Page<Hit>>> search(
      @RequestParam(required = false) final String sessionId,
      @RequestParam(required = false) final Integer limit,
      @RequestParam(required = false) final String cursor,
      @RequestParam(defaultValue = "false") final boolean includeInternal,
      final HistoryFilter filter) {
    final int size = Pagination.size(limit, DEFAULT_LIMIT, Pagination.MAX_LIMIT);
    final HistoryFilter base = filter.withoutText();
    final String rawText = filter.text();
    final String text = rawText == null ? null : rawText.toLowerCase(Locale.ROOT);
    return sessions
        .getSessionIds(includeInternal)
        .filter(id -> sessionId == null || sessionId.equals(id))
        .concatMap(id ->
            (filter.workflowId() == null
                    ? controlBus.getHistory(id)
                    // the tracker narrows by workflow before it builds and sorts summaries
                    : controlBus.getHistory(id, filter.workflowId()))
                .flatMapIterable(history -> history)
                .filter(base::matches)
                .map(run -> hit(id, run))
                .filter(hit -> text == null || contains(hit, text)))
        .sort(Comparator.comparing(Hit::startTime, Comparator.nullsLast(Comparator.reverseOrder())))
        .collectList()
        .map(hits ->
            ApiResponse.success(
                200, "Executions found", Pagination.page(hits, size, cursor, Hit::executionId)));
  }

  private static boolean contains(final Hit hit, final String lowerText) {
    return Stream.of(hit.executionId(), hit.workflowId(), hit.sessionId())
        .anyMatch(v -> v.toLowerCase(Locale.ROOT).contains(lowerText));
  }

  /**
   * Count the runs of every session that are running or queued, and that failed recently.
   *
   * @param hours how far back a failure counts (default 24)
   * @return the counts
   */
  @GetMapping("/executions/counts")
  @Operation(
      summary = "Count runs that need attention",
      description =
          "Across all sessions: runs RUNNING and QUEUED now, and runs with status FAILURE that"
              + " started in the last `hours` (default 24)."
              + " The history of each session is bounded by yukta.execution-log.retained-runs.")
  public Mono<ApiResponse<Counts>> counts(@RequestParam(defaultValue = "24") final int hours) {
    final Instant since = Instant.now().minus(Math.max(hours, 0), ChronoUnit.HOURS);
    return sessions
        .getSessionIds(false)
        .concatMap(id -> controlBus.getHistory(id).map(runs -> counts(runs, since)))
        .reduce(
            new Counts(0, 0, 0),
            (a, b) ->
                new Counts(
                    a.running() + b.running(), a.queued() + b.queued(), a.failed() + b.failed()))
        .map(counts -> ApiResponse.success(200, "Executions counted", counts));
  }

  /** Counts one session's runs, so no list of every session's runs is built. */
  private static Counts counts(final List<WorkflowExecutionSummary> runs, final Instant since) {
    int running = 0;
    int queued = 0;
    int failed = 0;
    for (final WorkflowExecutionSummary run : runs) {
      if (run.status() == null) {
        continue; // a switch on null throws; such a run counts nowhere, as before
      }
      switch (run.status()) {
        case RUNNING -> running++;
        case QUEUED -> queued++;
        case FAILURE -> {
          if (run.startTime() != null && !run.startTime().isBefore(since)) {
            failed++;
          }
        }
        default -> {}
      }
    }
    return new Counts(running, queued, failed);
  }

  private static Hit hit(final String sessionId, final WorkflowExecutionSummary run) {
    return new Hit(
        sessionId,
        run.executionId(),
        run.workflowId(),
        run.status(),
        run.startTime(),
        run.endTime(),
        ExecutionSummaryResponse.Nodes.from(run.nodes()),
        run.initiator());
  }
}
