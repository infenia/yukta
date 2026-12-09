// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.dto.request.WorkflowStartRequest;
import com.infenia.yukta.dto.response.ExecutionSummaryResponse;
import com.infenia.yukta.dto.response.WorkflowStartResponse;
import com.infenia.yukta.dto.response.WorkflowStopResponse;
import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.model.api.Page;
import com.infenia.yukta.plugin.control.StopMode;
import com.infenia.yukta.security.ApiKeys;
import com.infenia.yukta.security.ApiRole;
import com.infenia.yukta.security.CallerIdentity;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.control.StartOptions;
import com.infenia.yukta.service.control.SupervisedControl;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.control.gateway.WorkflowService;
import com.infenia.yukta.service.session.SessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;

/**
 * Starting workflows, stopping all runs of one, and listing a session's runs. Errors are not caught
 * here: core throws {@link NotFoundException} and the global handler picks the status.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(
    name = "Workflow API",
    description = "Endpoints for starting workflows and listing their executions")
// Query parameters bind to this record, which AOT cannot see from the method signature.
@RegisterReflectionForBinding(HistoryFilter.class)
@SuppressWarnings("PMD.ExcessiveImports")
public class WorkflowController {

  /** Session ID parameter description. */
  private static final String SESSION_ID = "Session ID";

  /** The workflow service. */
  private final WorkflowService workflowService;

  /** The control bus. */
  private final ControlBusGateway controlBus;

  /** Applies the stop. */
  private final SupervisedControl control;

  /** The session service. */
  private final SessionService sessionService;

  /** Holds a call with {@code ?wait=} until the run replies. */
  private final ReplyWait replyWait;

  /**
   * Start a workflow.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param body optional trigger payload, initiator and options
   * @param idempotencyKey optional key that makes retries return the original execution
   * @param wait seconds to wait for the run's REPLY terminal, or null to answer at once
   * @return the new execution ID, with the reply when one came in time
   */
  @PostMapping("/sessions/{sessionId}/workflows/{workflowId}/executions")
  @Operation(
      summary = "Start a workflow",
      description =
          "Starts the execution of a DAG workflow for a session. Answers 404 for an unknown"
              + " session or workflow and 429 when the execution limit is reached. 202 with the"
              + " execution id; with wait=<seconds>, 200 with the run's REPLY when it answers in"
              + " time (capped by yukta.reply.max-wait).")
  public Mono<ResponseEntity<ApiResponse<WorkflowStartResponse>>> startWorkflow(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId,
      @Parameter(description = "Workflow ID") @PathVariable final String workflowId,
      @Valid @RequestBody(required = false) @Nullable final WorkflowStartRequest body,
      @RequestHeader(value = "Idempotency-Key", required = false) final String idempotencyKey,
      @RequestParam(required = false) @Nullable final Integer wait) {
    final WorkflowStartRequest request =
        body == null ? new WorkflowStartRequest(null, null, null) : body;
    return Mono.deferContextual(context -> {
      final StartOptions options = request.options();
      if (options != null && !options.isEmpty() && !isAdmin(context)) {
        return Mono.error(
            new ResponseStatusException(
                HttpStatus.FORBIDDEN, "priority and version need the ADMIN role"));
      }
      final Map<String, Object> clean =
          StartOptions.withInitiator(request.payload(), initiator(request, context));
      final Map<String, Object> payload = options == null ? clean : options.into(clean);
      return replyWait.start(
          wait,
          payload,
          keyed -> workflowService.start(sessionId, workflowId, keyed, idempotencyKey),
          "Workflow start accepted");
    });
  }

  /** Whether the caller may set start options: an ADMIN key, or no key at all (auth is off). */
  private static boolean isAdmin(final ContextView context) {
    return context
        .<ApiKeys.Match>getOrEmpty(CallerIdentity.CONTEXT_KEY)
        .map(match -> match.role() == ApiRole.ADMIN)
        .orElse(true);
  }

  /**
   * Who starts the run: the name the request gives, else the name of the API key that made it, else
   * nobody known.
   */
  private static @Nullable String initiator(
      final WorkflowStartRequest request, final ContextView context) {
    final String named = request.initiator();
    if (named != null && !named.isBlank()) {
      return named.strip();
    }
    return context
        .<ApiKeys.Match>getOrEmpty(CallerIdentity.CONTEXT_KEY)
        .map(ApiKeys.Match::name)
        .orElse(null);
  }

  /**
   * Stop every active execution of a workflow.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param mode how to stop: DRAIN (default), CANCEL or KILL
   * @return the IDs of the executions that were signalled
   */
  @PostMapping("/sessions/{sessionId}/workflows/{workflowId}/executions/stop")
  @Operation(
      summary = "Stop all workflow executions",
      description =
          "Stops all active executions of a workflow and severs the trigger plugin input stream")
  public Mono<ApiResponse<WorkflowStopResponse>> stopWorkflow(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId,
      @Parameter(description = "Workflow ID") @PathVariable final String workflowId,
      @Parameter(
              description =
                  "DRAIN lets in-flight work finish (default), CANCEL cancels it, KILL stops at"
                      + " once")
          @RequestParam(defaultValue = "DRAIN")
          final StopMode mode) {
    return control
        .stopWorkflow(sessionId, workflowId, "Stopped via REST API", mode)
        .map(ids ->
            ApiResponse.success(
                200, "Workflow stop signals accepted", new WorkflowStopResponse(ids)));
  }

  /**
   * List a session's executions, newest first.
   *
   * @param sessionId the session
   * @param limit page size (default 500, at most 1000)
   * @param cursor execution ID of the last item of the previous page
   * @param filter narrows the list to workflow, status, text in the execution id, and start range
   * @return one page of execution summaries
   */
  @GetMapping("/sessions/{sessionId}/executions")
  @Operation(
      summary = "Get workflow history",
      description =
          "Lists the executions of a session, newest first, paged with limit and cursor."
              + " Narrow it with workflowId, status, text (text in the"
              + " execution id) and since/until (start time range, ISO date-time).")
  public Mono<ApiResponse<Page<ExecutionSummaryResponse>>> getWorkflowHistory(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId,
      @RequestParam(required = false) final Integer limit,
      @RequestParam(required = false) final String cursor,
      final HistoryFilter filter) {
    return sessionService
        .getSessionConfig(sessionId)
        .switchIfEmpty(Mono.error(() -> new NotFoundException("Session not found: " + sessionId)))
        .flatMap(config -> controlBus.getHistory(sessionId))
        .map(history ->
            history.stream().filter(filter::matches).map(ExecutionSummaryResponse::from).toList())
        .map(history ->
            ApiResponse.success(
                200,
                "Workflow history retrieved successfully",
                Pagination.page(
                    history,
                    Pagination.size(limit),
                    cursor,
                    ExecutionSummaryResponse::executionId)));
  }
}
