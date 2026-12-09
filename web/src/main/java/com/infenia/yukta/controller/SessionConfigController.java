// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.dto.request.ConfigRequest;
import com.infenia.yukta.dto.request.WorkflowDefinitionRequest;
import com.infenia.yukta.dto.response.ExecutionSummaryResponse;
import com.infenia.yukta.dto.response.SessionDetails;
import com.infenia.yukta.dto.response.SessionListItem;
import com.infenia.yukta.dto.response.WorkflowSummary;
import com.infenia.yukta.mapper.SessionMapper;
import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.model.api.Page;
import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.session.SessionService;
import com.infenia.yukta.service.workflow.ConfigRedactor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Session and workflow-definition discovery and configuration. Errors are not caught here: a
 * missing session or workflow becomes a {@link NotFoundException} and the global handler picks the
 * status. List endpoints are paged with {@code ?limit=&cursor=}.
 */
@Validated
@SuppressWarnings("PMD.ExcessiveImports")
@RestController
@RequestMapping("/api/v1/sessions")
@RequiredArgsConstructor
@Slf4j
@Tag(
    name = "Session API",
    description = "Endpoints for session and workflow discovery, configuration management")
public class SessionConfigController {

  /** Session ID parameter description. */
  private static final String SESSION_ID = "The unique identifier of the session";

  /** Default for the flags that are off unless asked for. */
  private static final String FALSE_DEFAULT = "false";

  /** Workflow ID parameter description. */
  private static final String WORKFLOW_ID = "The unique identifier of the workflow";

  /** The session service. */
  private final SessionService sessionService;

  /** The session mapper. */
  private final SessionMapper sessionMapper;

  /** Hides literal secrets in the definitions this controller hands out. */
  private final ConfigRedactor configRedactor;

  /** The control bus, which knows each session's run history. */
  private final ControlBusGateway controlBus;

  /**
   * Delete a session.
   *
   * @param sessionId the session
   * @param force cancel its active runs first
   * @return 204 once it is gone
   */
  @DeleteMapping("/{sessionId}")
  @Operation(
      summary = "Delete a session",
      description =
          "Removes the session, its workflows and their versions. Run history and logs stay and"
              + " age out with the log retention. Answers 409 with the run ids while runs are"
              + " active, unless force=true, which cancels them first. ADMIN keys only; a key"
              + " limited to sessions may delete only its own. Recorded in the control audit.")
  public Mono<ResponseEntity<Void>> deleteSession(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId,
      @Parameter(description = "Cancel active runs first")
          @RequestParam(defaultValue = FALSE_DEFAULT)
          final boolean force) {
    return sessionService
        .deleteSession(sessionId, force)
        .then(Mono.fromSupplier(() -> ResponseEntity.noContent().build()));
  }

  /**
   * Delete a workflow of a session.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param force cancel its active runs first
   * @return 204 once it is gone
   */
  @DeleteMapping("/{sessionId}/workflows/{workflowId}")
  @Operation(
      summary = "Delete a workflow",
      description =
          "Removes the workflow and its versions. Its runs stay readable. Answers 409 with the"
              + " run ids while its runs are active, unless force=true. ADMIN keys only."
              + " Recorded in the control audit.")
  public Mono<ResponseEntity<Void>> deleteWorkflow(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId,
      @Parameter(description = WORKFLOW_ID) @PathVariable final String workflowId,
      @Parameter(description = "Cancel active runs first")
          @RequestParam(defaultValue = FALSE_DEFAULT)
          final boolean force) {
    return sessionService
        .deleteWorkflow(sessionId, workflowId, force)
        .then(Mono.fromSupplier(() -> ResponseEntity.noContent().build()));
  }

  /**
   * Get one session.
   *
   * @param sessionId the session
   * @return its details
   */
  @GetMapping("/{sessionId}")
  @Operation(
      summary = "Get session details",
      description = "Retrieves details of a specific session including workflow IDs")
  public Mono<ApiResponse<SessionDetails>> getSessionDetails(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId) {
    return sessionService
        .getSessionConfig(sessionId)
        .switchIfEmpty(sessionNotFound(sessionId))
        .map(config ->
            ApiResponse.success(
                200,
                "Session details retrieved",
                sessionMapper.sessionConfigResponseToSessionDetails(config)));
  }

  /**
   * Get one session's complete configuration, the shape {@code POST /api/v1/sessions} accepts.
   *
   * @param sessionId the session
   * @return its metadata, tags with values, and every workflow definition
   */
  @GetMapping("/{sessionId}/config")
  @Operation(
      summary = "Get session configuration",
      description =
          "The full configuration of a session including tag values and workflow definitions,"
              + " so an editor can change it and send it back with POST /api/v1/sessions")
  public Mono<ResponseEntity<ApiResponse<ConfigRequest>>> getSessionConfig(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId) {
    return sessionService
        .getSessionConfig(sessionId)
        .switchIfEmpty(sessionNotFound(sessionId))
        .map(config ->
            ResponseEntity.ok()
                .eTag(sessionService.etag(config))
                .body(
                    ApiResponse.success(
                        200,
                        "Session configuration retrieved",
                        sessionMapper.toConfig(configRedactor.redact(config)))));
  }

  /**
   * List session IDs.
   *
   * @param limit page size (default 500, at most 1000)
   * @param cursor the last session ID of the previous page
   * @param includeInternal true to list internal sessions (supervisor workflows) too
   * @return one page of session IDs in alphabetical order
   */
  @GetMapping
  @Operation(
      summary = "List all sessions",
      description = "Lists session identifiers alphabetically, paged with limit and cursor.")
  public Mono<ApiResponse<Page<String>>> listSessions(
      @RequestParam(required = false) final Integer limit,
      @RequestParam(required = false) final String cursor,
      @RequestParam(defaultValue = FALSE_DEFAULT) final boolean includeInternal) {
    // one read of the store; internal sessions are left out by their tag, not one lookup each
    return sessionService
        .getSessionSummaries(includeInternal)
        .map(com.infenia.yukta.model.session.SessionSummary::sessionId)
        .collectList()
        .map(ids ->
            ApiResponse.success(
                200,
                "Sessions retrieved successfully",
                Pagination.page(ids, Pagination.size(limit), cursor, id -> id)));
  }

  /**
   * List session summaries.
   *
   * @param limit page size (default 500, at most 1000)
   * @param cursor the last session ID of the previous page
   * @param includeInternal true to list internal sessions (supervisor workflows) too
   * @return one page of summaries, read from storage in one query without the definitions
   */
  @GetMapping("/summaries")
  @Operation(
      summary = "List session summaries",
      description =
          "Lean per-session rows for table display, alphabetical by session ID. Only the session"
              + " settings and workflow counts are read, not the definitions. Paged with limit and"
              + " cursor.")
  public Mono<ApiResponse<Page<SessionListItem>>> listSessionSummaries(
      @RequestParam(required = false) final Integer limit,
      @RequestParam(required = false) final String cursor,
      @RequestParam(defaultValue = FALSE_DEFAULT) final boolean includeInternal) {
    // one read of the store for the whole list: no definitions are loaded, only counted
    return sessionService
        .getSessionSummaries(includeInternal)
        .collectList()
        .flatMap(summaries -> {
          final Page<com.infenia.yukta.model.session.SessionSummary> page =
              Pagination.page(
                  summaries,
                  Pagination.size(limit),
                  cursor,
                  com.infenia.yukta.model.session.SessionSummary::sessionId);
          return Flux.fromIterable(page.items())
              .map(sessionMapper::summaryToSessionListItem)
              .concatMap(this::withLastRun)
              .collectList()
              .map(items ->
                  ApiResponse.success(200, "Session summaries retrieved", page.withItems(items)));
        });
  }

  /** The item with its session's newest run; without one when the history cannot be read. */
  private Mono<SessionListItem> withLastRun(final SessionListItem item) {
    return controlBus
        .getHistory(item.sessionId())
        .map(history ->
            item.withLastRun(
                history.stream()
                    .max(
                        Comparator.comparing(
                            WorkflowExecutionSummary::startTime,
                            Comparator.nullsFirst(Comparator.naturalOrder())))
                    .map(ExecutionSummaryResponse::from)
                    .orElse(null)))
        .onErrorResume(e -> {
          log.atWarn().setCause(e).log("No run history for {}", item.sessionId());
          return Mono.just(item);
        })
        .defaultIfEmpty(item);
  }

  /**
   * Get one workflow definition.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @return the definition
   */
  @GetMapping("/{sessionId}/workflows/{workflowId}")
  @Operation(summary = "Get workflow", description = "Retrieves the definition of a workflow")
  public Mono<ResponseEntity<ApiResponse<WorkflowDefinitionRequest>>> getWorkflow(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId,
      @Parameter(description = WORKFLOW_ID) @PathVariable final String workflowId) {
    return sessionService
        .getSessionWorkflow(sessionId, workflowId)
        .switchIfEmpty(
            Mono.error(() ->
                new NotFoundException(
                    "Workflow not found: '" + workflowId + "' in session: '" + sessionId + "'")))
        .map(def ->
            ResponseEntity.ok()
                .eTag(sessionService.etag(def))
                .body(
                    ApiResponse.success(
                        200,
                        "Workflow retrieved",
                        sessionMapper.toWorkflow(configRedactor.redact(def)))));
  }

  /**
   * Create or replace one workflow.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param request its definition
   * @return an empty success response
   */
  @PutMapping("/{sessionId}/workflows/{workflowId}")
  @Operation(
      summary = "Save a workflow",
      description =
          "Creates or replaces one workflow of a session; the others stay as they are. With"
              + " If-Match (the ETag of GET) it answers 412 when the workflow changed since."
              + " ADMIN keys only.")
  public Mono<ApiResponse<Void>> saveWorkflow(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId,
      @Parameter(description = WORKFLOW_ID) @PathVariable final String workflowId,
      @Valid @RequestBody final WorkflowDefinitionRequest request) {
    if (!workflowId.equals(request.workflowId())) {
      throw new IllegalArgumentException(
          "workflowId in the body must be '" + workflowId + "', as in the path");
    }
    return sessionService
        .saveWorkflow(
            sessionId, sessionMapper.workflowDefinitionRequestToWorkflowDefinition(request))
        .thenReturn(ApiResponse.success(200, "Workflow saved", null));
  }

  /**
   * List a session's workflows with their latest execution status.
   *
   * @param sessionId the session
   * @return one summary per workflow
   */
  @GetMapping("/{sessionId}/workflows")
  @Operation(
      summary = "Get workflow summaries for a session",
      description =
          "All workflows of a session with node/edge counts and the latest execution status")
  public Mono<ApiResponse<List<WorkflowSummary>>> getSessionWorkflows(
      @Parameter(description = SESSION_ID) @PathVariable final String sessionId) {
    return sessionService
        .getSessionConfig(sessionId)
        .switchIfEmpty(sessionNotFound(sessionId))
        .flatMap(config ->
            sessionService
                .getLatestExecutionStatusByWorkflow(sessionId)
                .map(statuses ->
                    config.workflows().values().stream()
                        .map(def ->
                            new WorkflowSummary(
                                def.workflowId(),
                                def.description(),
                                def.nodes().size(),
                                def.edges().size(),
                                statuses.containsKey(def.workflowId())
                                    ? statuses.get(def.workflowId()).status()
                                    : null))
                        .toList()))
        .map(summaries -> ApiResponse.success(200, "Workflow summaries retrieved", summaries));
  }

  /**
   * Create or update a session and its workflows.
   *
   * @param request the session configuration
   * @return an empty success response
   */
  @PostMapping
  @Operation(
      summary = "Apply session configuration",
      description =
          "Initializes a new session or updates an existing session's configuration at runtime,"
              + " including its workflow definitions. With If-Match (the ETag of GET"
              + " /api/v1/sessions/{sessionId}/config) it answers 412 when the session changed"
              + " since.")
  public Mono<ApiResponse<Void>> applyConfig(@Valid @RequestBody final ConfigRequest request) {
    return sessionService
        .applyConfig(sessionMapper.configRequestToSessionConfigData(request))
        .thenReturn(ApiResponse.success(200, "Configuration applied successfully", null));
  }

  private static <T> Mono<T> sessionNotFound(final String sessionId) {
    return Mono.error(() -> new NotFoundException("Session not found: " + sessionId));
  }
}
