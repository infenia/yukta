// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.dto.request.ConversationMessageRequest;
import com.infenia.yukta.dto.response.ConversationEventResponse;
import com.infenia.yukta.dto.response.ConversationResponse;
import com.infenia.yukta.dto.response.ConversationSteerResponse;
import com.infenia.yukta.mapper.ConversationMapper;
import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.model.api.Page;
import com.infenia.yukta.model.execution.WorkflowProgress;
import com.infenia.yukta.plugin.agent.AgentConversation;
import com.infenia.yukta.security.ApiKeys;
import com.infenia.yukta.security.CallerIdentity;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.agent.AgentChange;
import com.infenia.yukta.service.agent.AgentConversationQueries;
import com.infenia.yukta.service.agent.AgentSteering;
import com.infenia.yukta.service.control.SupervisedControl;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Reads the conversations with AI agents (lists, one conversation, its events and one live stream
 * for a run and the runs below it) and steers them (a message). Reading needs only VIEWER; steering
 * needs OPERATOR and the steerAudience of the conversation. A conversation of a session the caller
 * does not reach is 404, as one that does not exist.
 *
 * <p>The text of a conversation is written by an AI agent: show it as untrusted plain text.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "yukta.agents",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@SuppressWarnings({
  "PMD.ExcessiveImports",
  "PMD.CouplingBetweenObjects",
  "PMD.UseObjectForClearerAPI"
})
@Tag(name = "Agent Conversations API", description = "Read the conversations with AI agents")
public class ConversationsController {

  /** The default of the options that are on unless a client turns them off. */
  private static final String ON_BY_DEFAULT = "true";

  /** Most streams of the conversation changes one key may hold open. */
  private static final int MAX_STREAMS_PER_KEY = 50;

  /** Conversation ID parameter description. */
  private static final String CONVERSATION_ID = "Conversation ID";

  /** The states parameter description. */
  private static final String STATES =
      "Comma-separated states: STARTING, RUNNING, WAITING, IDLE, ENDED; none means all";

  /** The kinds parameter description. */
  private static final String KINDS =
      "Comma-separated event kinds: STATE, MESSAGE, TOOL, PLAN, REQUEST, TERMINAL, RESULT, NOTICE;"
          + " none means all";

  /** Reads the conversations. */
  private final AgentConversationQueries queries;

  /** Maps them to responses. */
  private final ConversationMapper mapper;

  /** Resolves a run for a request. */
  private final ExecutionAccess access;

  /** Sends the commands to the agents as control commands. */
  private final SupervisedControl control;

  /** Lists the conversations the caller reaches. */
  @GetMapping("/conversations")
  @Operation(
      summary = "List agent conversations",
      description =
          "The conversations of all sessions the caller reaches, newest first. Narrow them with"
              + " state, sessionId and executionId; with executionId, tree=true (the default) also"
              + " lists those of the runs below it. Paged with limit (default 100, at most 500) and"
              + " cursor. An unknown state is a 400.")
  public Mono<ApiResponse<Page<ConversationResponse>>> listConversations(
      @Parameter(description = STATES) @RequestParam(required = false) final String state,
      @Parameter(description = "Only this session") @RequestParam(required = false)
          final String sessionId,
      @Parameter(description = "Only this run") @RequestParam(required = false)
          final String executionId,
      @Parameter(description = "With executionId: also the runs below it (default true)")
          @RequestParam(defaultValue = ON_BY_DEFAULT)
          final boolean tree,
      @Parameter(description = "Most conversations returned (default 100, at most 500)")
          @RequestParam(required = false)
          final Integer limit,
      @Parameter(description = "nextCursor of the previous page") @RequestParam(required = false)
          final String cursor) {
    return reach()
        .flatMapMany(reaches ->
            queries.all(
                new AgentConversationQueries.Scope(
                    sessionId, executionId, tree, AgentConversationQueries.states(state), reaches)))
        .collectList()
        .map(all -> page(all, limit, cursor));
  }

  /** Lists the conversations of a run and, by default, of the runs below it. */
  @GetMapping("/executions/{executionId}/conversations")
  @Operation(
      summary = "List the agent conversations of a run",
      description =
          "The conversations of the run and, with tree=true (the default), of its child runs,"
              + " newest first. 404 for an unknown run or one of a session the caller does not"
              + " reach.")
  public Mono<ApiResponse<Page<ConversationResponse>>> listRunConversations(
      @Parameter(description = "Execution ID") @PathVariable final String executionId,
      @Parameter(description = "Also the runs below it (default true)")
          @RequestParam(defaultValue = ON_BY_DEFAULT)
          final boolean tree,
      @Parameter(description = STATES) @RequestParam(required = false) final String state,
      @Parameter(description = "Most conversations returned (default 100, at most 500)")
          @RequestParam(required = false)
          final Integer limit,
      @Parameter(description = "nextCursor of the previous page") @RequestParam(required = false)
          final String cursor) {
    return reach()
        .flatMap(reaches -> run(executionId, reaches).thenReturn(reaches))
        .flatMapMany(reaches ->
            queries.all(
                new AgentConversationQueries.Scope(
                    null, executionId, tree, AgentConversationQueries.states(state), reaches)))
        .collectList()
        .map(all -> page(all, limit, cursor));
  }

  private ApiResponse<Page<ConversationResponse>> page(
      final List<AgentConversation> all, final Integer limit, final String cursor) {
    final Page<AgentConversation> page =
        Pagination.page(
            all,
            Pagination.size(
                limit, AgentConversationQueries.DEFAULT_LIST, AgentConversationQueries.MAX_LIST),
            cursor,
            AgentConversation::id);
    return ApiResponse.success(
        200,
        "Conversations retrieved",
        page.withItems(page.items().stream().map(mapper::toResponse).toList()));
  }

  /** Reads one conversation. */
  @GetMapping("/conversations/{id}")
  @Operation(
      summary = "Read an agent conversation",
      description = "The conversation record. 404 when it is unknown or of an unreachable session.")
  public Mono<ApiResponse<ConversationResponse>> getConversation(
      @Parameter(description = CONVERSATION_ID) @PathVariable final String id) {
    return reach()
        .flatMap(reaches -> queries.require(id, reaches))
        .map(mapper::toResponse)
        .map(conversation -> ApiResponse.success(200, "Conversation retrieved", conversation));
  }

  /** Reads a page of the events of a conversation. */
  @GetMapping("/conversations/{id}/events")
  @Operation(
      summary = "Read the events of an agent conversation",
      description =
          "A page of events in the order of their sequence numbers, from the start or after cursor."
              + " limit defaults to 100, at most 500. Terminal output is kept in a ring of bytes,"
              + " so an old chunk may be gone.")
  public Mono<ApiResponse<Page<ConversationEventResponse>>> getEvents(
      @Parameter(description = CONVERSATION_ID) @PathVariable final String id,
      @Parameter(description = "nextCursor of the previous page") @RequestParam(required = false)
          final String cursor,
      @Parameter(description = "Most events returned (default 100, at most 500)")
          @RequestParam(required = false)
          final Integer limit,
      @Parameter(description = KINDS) @RequestParam(required = false) final String kinds) {
    final Set<com.infenia.yukta.plugin.agent.AgentEventKind> wanted =
        AgentConversationQueries.kinds(kinds);
    final Long given = Pagination.numbered(cursor, seq -> seq);
    final long after = given == null ? 0 : given;
    return reach()
        .flatMap(reaches -> queries.events(id, after, limit == null ? 0 : limit, wanted, reaches))
        .map(page ->
            ApiResponse.success(
                200,
                "Conversation events retrieved",
                Pagination.after(
                    page.events().stream().map(mapper::toResponse).toList(), page.next())));
  }

  /** Streams the conversations of a run tree. */
  @GetMapping(
      value = "/executions/{executionId}/conversations/stream",
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @Operation(
      summary = "Stream the agent conversations of a run",
      description =
          "Server-sent events for the run and, with tree=true (the default), the runs below it."
              + " The event named conversation carries a conversation record (on connect one for"
              + " each conversation, then on every change); the event named event carries a"
              + " conversation event. The SSE id is the change sequence number, and Last-Event-ID"
              + " resumes after it: a client gets exactly what it missed, no gap and no"
              + " duplicate. For a terminal agent a new client gets the latest screen before the"
              + " live output; terminal=false leaves out the output and sends screens only. The"
              + " stream ends when the run does, and ends early for a client that falls too far"
              + " behind, which resumes with Last-Event-ID.")
  @SuppressWarnings("PMD.UseObjectForClearerAPI")
  public Flux<ServerSentEvent<Object>> streamConversations(
      @Parameter(description = "Execution ID") @PathVariable final String executionId,
      @Parameter(description = "Also the runs below it (default true)")
          @RequestParam(defaultValue = ON_BY_DEFAULT)
          final boolean tree,
      @Parameter(description = "Only this conversation") @RequestParam(required = false)
          final String conversationId,
      @Parameter(description = KINDS) @RequestParam(required = false) final String kinds,
      @Parameter(description = "false: no terminal output, screens only")
          @RequestParam(defaultValue = ON_BY_DEFAULT)
          final boolean terminal,
      @RequestHeader(value = "Last-Event-ID", required = false) final String lastEventId) {
    final Set<com.infenia.yukta.plugin.agent.AgentEventKind> wanted =
        AgentConversationQueries.kinds(kinds);
    return reach()
        .flatMap(reaches -> run(executionId, reaches).thenReturn(reaches))
        .flatMapMany(reaches ->
            SseStreams.named(
                queries
                    .follow(
                        new AgentConversationQueries.Follow(
                            executionId,
                            tree,
                            conversationId,
                            wanted,
                            terminal,
                            resumeAfter(lastEventId),
                            reaches))
                    .map(this::toEvent),
                SseStreams.HEARTBEAT,
                MAX_STREAMS_PER_KEY));
  }

  /** Sends a message to the agent. */
  @PostMapping("/conversations/{id}/messages")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(
      summary = "Send a message to an agent",
      description =
          "A control command: ordered, reviewed and audited. The message waits for the end of the"
              + " agent's turn (queued) unless the agent takes it during the turn. 403 when the"
              + " caller may not steer this conversation (role OPERATOR and the steerAudience), 404"
              + " when it is unknown or not reachable, 409 NOT_LIVE or UNSUPPORTED (with the"
              + " capability), 413 over max-message-bytes, 429 over messages-per-minute.")
  public Mono<ApiResponse<ConversationSteerResponse>> sendMessage(
      @Parameter(description = CONVERSATION_ID) @PathVariable final String id,
      @Valid @RequestBody final ConversationMessageRequest body) {
    // DEFERRED(agent-control): interrupt-and-send is held back for a future release.
    if (body.interrupts()) {
      return Mono.error(new IllegalArgumentException("interrupt is not available in this release"));
    }
    return reach()
        .flatMap(reaches -> queries.require(id, reaches))
        .flatMap(conversation ->
            control
                .agentMessage(
                    conversation.executionId(), conversation.nodeId(), id, body.text(), false)
                .thenReturn(
                    new ConversationSteerResponse(AgentSteering.willQueue(conversation, false))))
        .map(answer -> ApiResponse.success(202, "Message accepted", answer));
  }

  // DEFERRED(agent-control): held back for a future release, needs more testing. Not dead code.
  // The interrupt, end and terminal endpoints (POST /conversations/{id}/interrupt, /end,
  // /terminal/input, /terminal/resize and GET /terminal/screen) were removed in the commit that
  // added this note; restore them from git history when the feature returns.

  private ServerSentEvent<Object> toEvent(final AgentChange change) {
    final ServerSentEvent.Builder<Object> event =
        ServerSentEvent.<Object>builder().id(String.valueOf(change.seq()));
    return switch (change) {
      case AgentChange.ConversationChanged changed ->
          event.event("conversation").data(mapper.toResponse(changed.conversation())).build();
      case AgentChange.EventAppended appended ->
          event.event("event").data(mapper.toResponse(appended.event())).build();
    };
  }

  /** The number a reconnecting client holds; 0 when the header is missing or not a number. */
  private static long resumeAfter(final String lastEventId) {
    if (lastEventId == null) {
      return 0;
    }
    try {
      return Math.max(0, Long.parseLong(lastEventId.trim()));
    } catch (final NumberFormatException e) {
      return 0;
    }
  }

  /** The run of the request; 404 when it is unknown or of a session the caller does not reach. */
  private Mono<WorkflowProgress> run(final String executionId, final Predicate<String> reaches) {
    return access
        .require(null, executionId)
        .filter(progress -> reaches.test(progress.sessionId()))
        .switchIfEmpty(
            Mono.error(() -> new NotFoundException("Execution not found: " + executionId)));
  }

  /** Which sessions the caller reaches: all, unless the key is limited to some. */
  private static Mono<Predicate<String>> reach() {
    return Mono.deferContextual(context -> {
      final ApiKeys.Match key = context.getOrDefault(CallerIdentity.CONTEXT_KEY, null);
      final Predicate<String> reaches = key == null ? session -> true : key::reaches;
      return Mono.just(reaches);
    });
  }
}
