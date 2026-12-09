// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.infenia.yukta.dto.response.InputRequestView;
import com.infenia.yukta.edition.EditionInfo;
import com.infenia.yukta.filter.AgentCredentialFilter;
import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.plugin.control.ApprovalNeed;
import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.control.SupervisorCapabilities;
import com.infenia.yukta.plugin.control.SupervisorContract;
import com.infenia.yukta.plugin.control.engine.Cause;
import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.EngineReads;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.control.engine.SignalJson;
import com.infenia.yukta.plugin.input.InputRequest;
import com.infenia.yukta.plugin.util.SupervisorResultMapper;
import com.infenia.yukta.service.ConflictException;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.supervisor.SupervisorHost;
import com.infenia.yukta.service.supervisor.agent.AgentHub;
import com.infenia.yukta.service.supervisor.engine.SupervisorQueries;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/**
 * The API of an application that operates a supervisor of type {@code http}. It is reached with the
 * credential of that supervisor only ({@code AgentCredentialFilter}); everything it sends is a
 * directive that the supervisor checks like any engine's.
 */
// Jackson serializes the sealed Signal subtypes, which AOT cannot see from SignalEnvelope.
@RegisterReflectionForBinding({
  Signal.Event.class,
  Signal.Tick.class,
  Signal.Review.class,
  Signal.Delegated.class,
  Signal.Consulted.class,
  Signal.Started.class
})
@RestController
@RequestMapping(AgentCredentialFilter.PATH)
@RequiredArgsConstructor
@Tag(
    name = "Agent API",
    description = "For an application that is the decision maker of a supervisor")
@SuppressWarnings({
  "PMD.ExcessiveImports",
  "PMD.CouplingBetweenObjects",
  "PMD.GodClass",
  "PMD.TooManyMethods"
})
public class AgentApiController {

  private static final int MAX_POLL_SECONDS = 25;
  private static final int MAX_BATCH = 50;
  private static final long POLL_WINDOW_MILLIS = 200;

  private static final String EXPOSE_REP = "EI_EXPOSE_REP";
  private static final String COPIED = "the compact constructor stores an unmodifiable copy";
  private static final String HELD = "held";
  private static final String OWNED_RUNNING = "owned.running";
  private static final String NO_OPINION = "NO_OPINION";
  private static final String TICK = "tick";

  private static final Set<String> VERDICTS = Set.of("ALLOW", "DENY", "REQUIRE_APPROVAL");

  private final AgentHub hub;
  private final SupervisorHost host;
  private final ObjectMapper json;
  private final EditionInfo edition;

  /**
   * A signal on the stream.
   *
   * @param v the version of the envelope, {@link EventsController#VERSION}
   * @param cursor where the stream is; resume with {@code after=<cursor>}
   * @param kind the signal kind
   * @param signal the signal in its wire form ({@link SignalJson}), with {@code type}
   */
  public record SignalEnvelope(int v, long cursor, String kind, Map<String, Object> signal) {

    /**
     * The signal in its wire form, as a copy so the envelope cannot be changed through it.
     *
     * @return a copy of the signal
     */
    @Override
    public Map<String, Object> signal() {
      return new LinkedHashMap<>(signal);
    }
  }

  /**
   * Who the credential is.
   *
   * @param supervisor the supervisor id
   * @param contract the contract version
   * @param connected whether the supervisor is running an {@code http} engine
   */
  public record SelfView(
      String supervisor, int contract, boolean connected, List<String> features) {

    /** Copies the feature list. */
    public SelfView {
      features = List.copyOf(features);
    }
  }

  /**
   * A directive from the agent.
   *
   * @param key an idempotency key; a repeat is applied once
   * @param cause {@code event:<id>}, {@code answers:<id>}, {@code tick} or {@code initiative}
   * @param reason why; required for a command nobody prompted
   * @param ifStatus only if the run is in this status
   * @param command the command: {@code type}, {@code executionId} (or {@code target}: {@code
   *     execution:<id>}, {@code workflow:<id>}, {@code owned.running} or {@code held}, at most 200
   *     executions, each applied and audited alone) and its own fields
   */
  @SuppressFBWarnings(value = EXPOSE_REP, justification = COPIED)
  @JsonIgnoreProperties(ignoreUnknown = true)
  public record DirectiveBody(
      String key,
      @Nullable String cause,
      @Nullable String reason,
      @Nullable String ifStatus,
      Map<String, Object> command) {

    /** Keeps an unmodifiable copy of the command; a field of it may be null. */
    public DirectiveBody {
      if (command != null) {
        command = Collections.unmodifiableMap(new LinkedHashMap<>(command));
      }
    }
  }

  /**
   * The answer to a review.
   *
   * @param verdict {@code ALLOW}, {@code DENY}, {@code REQUIRE_APPROVAL} or {@code NO_OPINION}
   * @param reason why
   * @param approval what approval {@code REQUIRE_APPROVAL} asks for: {@code risk}, {@code route},
   *     {@code ttlSeconds}, {@code onTimeout}, {@code defaultDecision}; or {@code null}
   */
  @SuppressFBWarnings(value = EXPOSE_REP, justification = COPIED)
  @JsonIgnoreProperties(ignoreUnknown = true)
  public record VerdictBody(
      String verdict, @Nullable String reason, @Nullable Map<String, Object> approval) {

    /** Keeps an unmodifiable copy. */
    public VerdictBody {
      if (approval != null) {
        approval = Collections.unmodifiableMap(new LinkedHashMap<>(approval));
      }
    }
  }

  /**
   * The answer to a delegation.
   *
   * @param answer the answer
   */
  @SuppressFBWarnings(value = EXPOSE_REP, justification = COPIED)
  @JsonIgnoreProperties(ignoreUnknown = true)
  public record AnswerBody(Map<String, Object> answer) {

    /** Keeps an unmodifiable copy of the answer; a field of it may be null. */
    public AnswerBody {
      if (answer != null) {
        answer = Collections.unmodifiableMap(new LinkedHashMap<>(answer));
      }
    }
  }

  /**
   * Who the credential is.
   *
   * @param exchange the request
   * @return the supervisor
   */
  @GetMapping("/self")
  @Operation(summary = "Who the agent credential is")
  public Mono<ApiResponse<SelfView>> self(final ServerWebExchange exchange) {
    final String id = supervisor(exchange);
    return Mono.just(
        ApiResponse.success(
            200,
            "Agent",
            new SelfView(
                id,
                SupervisorContract.VERSION,
                hub.channel(id).isPresent(),
                edition.allFeatures())));
  }

  /**
   * The signals of the supervisor as they happen.
   *
   * @param exchange the request
   * @return a server-sent event stream; best effort, so read the executions to catch up
   */
  @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @Operation(summary = "Stream the signals of the supervisor")
  public Flux<ServerSentEvent<SignalEnvelope>> events(
      final ServerWebExchange exchange,
      @RequestParam(defaultValue = "-1") final long after,
      @RequestHeader(value = "Last-Event-ID", required = false) final String lastEventId) {
    final long seen = SseStreams.parse(lastEventId);
    final long from = seen < 0 ? after : seen;
    final String id = supervisor(exchange);
    final AgentHub.Channel channel = channel(id);
    final Flux<SignalEnvelope> envelopes =
        channel
            .signalsAfter(from < 0 ? channel.cursor() : from)
            .map(s -> envelope(s.cursor(), s.signal()))
            // a revoked or rotated credential ends the stream at once
            .takeUntilOther(hub.credentialChanges().filter(id::equals));
    return SseStreams.named(
        envelopes.map(e -> SseStreams.event(String.valueOf(e.cursor()), e.kind(), e)),
        SseStreams.HEARTBEAT,
        SseStreams.DEFAULT_MAX_PER_KEY);
  }

  /**
   * The signals after a cursor, waiting up to 25 seconds for the first one: a poll, for a client
   * that cannot hold a stream open (an AI agent over MCP).
   *
   * @param exchange the request
   * @param after the cursor of the last signal seen
   * @param waitSeconds how long to wait when there is none yet (at most 25)
   * @return the signals that were there, at most 50, and the cursor to continue from
   */
  @GetMapping("/signals")
  @Operation(summary = "Poll the signals after a cursor")
  public Mono<ApiResponse<SignalBatch>> next(
      final ServerWebExchange exchange,
      @RequestParam(defaultValue = "0") final long after,
      @RequestParam(name = "wait", defaultValue = "0") final int waitSeconds) {
    final Duration wait = Duration.ofSeconds(Math.clamp(waitSeconds, 0, MAX_POLL_SECONDS));
    return channel(supervisor(exchange))
        .signalsAfter(after)
        .map(s -> envelope(s.cursor(), s.signal()))
        // the window starts at the first signal, so stored signals come back at once even with
        // no wait, and a burst is gathered into one batch
        .bufferTimeout(MAX_BATCH, Duration.ofMillis(POLL_WINDOW_MILLIS))
        .next()
        .timeout(wait.plusMillis(2 * POLL_WINDOW_MILLIS), Mono.just(List.of()))
        .map(batch -> {
          final List<SignalEnvelope> some = batch.stream().limit(MAX_BATCH).toList();
          final long cursor = some.isEmpty() ? after : some.get(some.size() - 1).cursor();
          return ApiResponse.success(200, "Signals", new SignalBatch(cursor, some));
        });
  }

  /**
   * A batch of signals.
   *
   * @param cursor where to continue from
   * @param signals the signals, oldest first; empty when nothing happened in time
   */
  public record SignalBatch(long cursor, List<SignalEnvelope> signals) {

    /** Keeps an unmodifiable copy of the signals. */
    public SignalBatch {
      signals = List.copyOf(signals);
    }
  }

  /**
   * The owned state with a cursor: read it, then stream {@code events?after=<cursor>} and nothing
   * is missed that is still remembered (the newest {@value AgentHub#REMEMBERED} signals).
   *
   * @param exchange the request
   * @return the cursor, the executions and the open input requests
   */
  @GetMapping("/snapshot")
  @Operation(summary = "The owned state and a cursor to resume the stream from")
  public Mono<ApiResponse<SnapshotView>> snapshot(final ServerWebExchange exchange) {
    final AgentHub.Channel channel = channel(supervisor(exchange));
    final long cursor = channel.cursor();
    return Mono.zip(
            channel.reads().executions(null, SupervisorContract.SELECTOR_CAP).collectList(),
            channel.reads().openInputs(SupervisorContract.SELECTOR_CAP).collectList())
        .map(both ->
            ApiResponse.success(
                200,
                "Snapshot",
                new SnapshotView(
                    cursor, both.getT1(), both.getT2(), host.held(supervisor(exchange)))));
  }

  /**
   * The owned state at a cursor.
   *
   * @param cursor where the stream was when it was read
   * @param executions the owned executions
   * @param inputs the open input requests
   * @param held the executions this supervisor paused and still holds
   */
  public record SnapshotView(
      long cursor,
      List<EngineReads.RunView> executions,
      List<InputRequest> inputs,
      List<String> held) {

    /** Keeps unmodifiable copies of the lists. */
    public SnapshotView {
      executions = List.copyOf(executions);
      inputs = List.copyOf(inputs);
      held = List.copyOf(held);
    }
  }

  /**
   * The executions the supervisor owns.
   *
   * @param exchange the request
   * @param status only this status
   * @param limit most rows (at most 200)
   * @return the executions, newest first
   */
  @GetMapping("/executions")
  @Operation(summary = "List the owned executions")
  public Mono<ApiResponse<List<EngineReads.RunView>>> executions(
      final ServerWebExchange exchange,
      @RequestParam(required = false) final String status,
      @RequestParam(defaultValue = "50") final int limit) {
    return channel(supervisor(exchange))
        .reads()
        .executions(SupervisorQueries.statusNamed(status), limit)
        .collectList()
        .map(rows -> ApiResponse.success(200, "Executions", rows));
  }

  /**
   * The open input requests of the owned units.
   *
   * @param exchange the request
   * @param limit most rows (at most 200)
   * @return the requests
   */
  @GetMapping("/inputs")
  @Operation(summary = "List the open input requests")
  public Mono<ApiResponse<List<InputRequestView>>> inputs(
      final ServerWebExchange exchange, @RequestParam(defaultValue = "50") final int limit) {
    return channel(supervisor(exchange))
        .reads()
        .openInputs(limit)
        .map(request -> InputRequestView.from(request, null))
        .collectList()
        .map(rows -> ApiResponse.success(200, "Input requests", rows));
  }

  /**
   * One owned execution with the status of its nodes.
   *
   * @param exchange the request
   * @param executionId the execution
   * @return the execution, or 404 when it is unknown or not owned
   */
  @GetMapping("/executions/{executionId}")
  @Operation(summary = "Read one owned execution with its node statuses")
  public Mono<ApiResponse<EngineReads.RunDetail>> execution(
      final ServerWebExchange exchange, @PathVariable final String executionId) {
    return channel(supervisor(exchange))
        .reads()
        .execution(executionId)
        .map(run -> ApiResponse.success(200, "Execution", run))
        .switchIfEmpty(Mono.error(new NotFoundException("Execution not found: " + executionId)));
  }

  /**
   * The newest log lines of an owned execution, cleaned of secrets and cut short.
   *
   * @param exchange the request
   * @param executionId the execution
   * @param tail how many lines at most (up to 200)
   * @return the lines, oldest first; 404 when the execution is unknown or not owned
   */
  @GetMapping("/executions/{executionId}/logs")
  @Operation(summary = "Read the newest log lines of an owned execution")
  public Mono<ApiResponse<List<String>>> logs(
      final ServerWebExchange exchange,
      @PathVariable final String executionId,
      @RequestParam(defaultValue = "50") final int tail) {
    final EngineReads reads = channel(supervisor(exchange)).reads();
    return reads
        .execution(executionId)
        .switchIfEmpty(Mono.error(new NotFoundException("Execution not found: " + executionId)))
        .thenMany(reads.logs(executionId, tail))
        .collectList()
        .map(lines -> ApiResponse.success(200, "Log lines", lines));
  }

  /**
   * The shape of a workflow the supervisor owns something in: its nodes and edges, no settings.
   *
   * @param exchange the request
   * @param sessionId the session
   * @param workflowId the workflow
   * @return the shape, or 404 when it is unknown or owns nothing there
   */
  @GetMapping("/workflows/{sessionId}/{workflowId}")
  @Operation(summary = "Read the shape of an owned workflow")
  public Mono<ApiResponse<EngineReads.WorkflowView>> workflow(
      final ServerWebExchange exchange,
      @PathVariable final String sessionId,
      @PathVariable final String workflowId) {
    return channel(supervisor(exchange))
        .reads()
        .workflow(sessionId, workflowId)
        .map(shape -> ApiResponse.success(200, "Workflow", shape))
        .switchIfEmpty(Mono.error(new NotFoundException("Workflow not found: " + workflowId)));
  }

  /**
   * The scheduler limits and load, for the owner of the server.
   *
   * @param exchange the request
   * @return the limits, or 404 for a supervisor that does not own the server
   */
  @GetMapping("/scheduler")
  @Operation(summary = "Read the scheduler (server owner only)")
  public Mono<ApiResponse<EngineReads.SchedulerView>> scheduler(final ServerWebExchange exchange) {
    return channel(supervisor(exchange))
        .reads()
        .scheduler()
        .map(view -> ApiResponse.success(200, "Scheduler", view))
        .switchIfEmpty(
            Mono.error(new NotFoundException("This supervisor does not own the server")));
  }

  /**
   * Sends a command. The supervisor checks it (ownership, allowed commands, reason and initiative
   * for a command nobody prompted, rate, dry run) before it has any effect.
   *
   * @param exchange the request
   * @param body the directive
   * @return accepted when handed to the supervisor, which does not mean it was applied
   */
  @PostMapping("/directives")
  @Operation(summary = "Send a command")
  @SuppressWarnings({
    "PMD.CyclomaticComplexity",
    "PMD.UseConcurrentHashMap",
    "PMD.AvoidInstantiatingObjectsInLoops"
  })
  public Mono<ApiResponse<Void>> directive(
      final ServerWebExchange exchange, @RequestBody final DirectiveBody body) {
    final String supervisor = supervisor(exchange);
    final AgentHub.Channel channel = channel(supervisor);
    if (body.key() == null || body.key().isBlank() || body.command() == null) {
      throw new IllegalArgumentException("A directive needs a key and a command");
    }
    final RunStatus ifStatus = SupervisorQueries.statusNamed(body.ifStatus());
    final Cause cause = cause(body.cause());
    final String causeId = cause.id();
    if (cause.kind() == Cause.Kind.ANSWERS
        && !channel.claimAnswer(
            "command", java.util.Objects.requireNonNull(causeId), Instant.now())) {
      throw new ConflictException(
          "cause " + cause.text() + " answers no open request, or it was answered before");
    }
    if (cause.kind() == Cause.Kind.EVENT
        && !channel.sent(java.util.Objects.requireNonNull(causeId))) {
      // the server, not the agent, says what a directive reacts to: an unknown id is initiative
      // in disguise and would skip the initiative list, the reason and its rate limit
      throw new IllegalArgumentException(
          "cause " + cause.text() + " names no signal sent to this supervisor");
    }
    final Map<String, Object> raw = body.command();
    if (raw.get("executionId") == null && raw.get("target") != null) {
      return expand(supervisor, channel, raw.get("target").toString())
          .map(ids -> {
            for (final String id : ids) {
              final Map<String, Object> one = new HashMap<>(raw);
              one.remove("target");
              one.put("executionId", id);
              offer(
                  channel,
                  new Directive.Command(
                      body.key() + "#" + id, command(one), cause, body.reason(), ifStatus));
            }
            return ApiResponse.<Void>success(
                202,
                "Directive accepted for "
                    + ids.size()
                    + " executions"
                    + (ids.size() >= SupervisorContract.SELECTOR_CAP ? " (the most allowed)" : ""),
                null);
          });
    }
    offer(channel, new Directive.Command(body.key(), command(raw), cause, body.reason(), ifStatus));
    return Mono.just(ApiResponse.success(202, "Directive accepted", null));
  }

  private SignalEnvelope envelope(final long cursor, final Signal signal) {
    return new SignalEnvelope(
        EventsController.VERSION, cursor, signal.kind().name(), SignalJson.toWire(signal, json));
  }

  private static void offer(final AgentHub.Channel channel, final Directive.Command directive) {
    if (!channel.offer(directive)) {
      throw new ConflictException("The supervisor is not taking directives");
    }
  }

  /** The executions a selector names, at most {@link SupervisorContract#SELECTOR_CAP}. */
  private Mono<List<String>> expand(
      final String supervisor, final AgentHub.Channel channel, final String selector) {
    final int cap = SupervisorContract.SELECTOR_CAP;
    if (selector.startsWith("execution:") && selector.length() > "execution:".length()) {
      return Mono.just(List.of(selector.substring("execution:".length())));
    }
    if (HELD.equals(selector)) {
      return Mono.just(host.held(supervisor).stream().limit(cap).toList());
    }
    if (OWNED_RUNNING.equals(selector)) {
      return channel
          .reads()
          .executions(RunStatus.RUNNING, cap)
          .map(EngineReads.RunView::executionId)
          .collectList();
    }
    if (selector.startsWith("workflow:") && selector.length() > "workflow:".length()) {
      final String workflow = selector.substring("workflow:".length());
      return channel
          .reads()
          .executions(null, cap)
          .filter(run -> workflow.equals(run.workflowId()))
          .map(EngineReads.RunView::executionId)
          .collectList();
    }
    throw new IllegalArgumentException(
        "target must be execution:<id>, workflow:<id>, owned.running or held");
  }

  /**
   * Answers a review.
   *
   * @param exchange the request
   * @param id the review id
   * @param body the verdict
   * @return accepted
   */
  @PostMapping("/reviews/{id}")
  @Operation(summary = "Answer a review")
  public Mono<ApiResponse<Void>> review(
      final ServerWebExchange exchange,
      @PathVariable final String id,
      @RequestBody final VerdictBody body) {
    final AgentHub.Channel channel = channel(supervisor(exchange));
    final String verdict =
        body.verdict() == null ? "" : body.verdict().toUpperCase(java.util.Locale.ROOT);
    final Directive directive;
    if (NO_OPINION.equals(verdict)) {
      directive = new Directive.NoOpinion(id);
    } else if (VERDICTS.contains(verdict)) {
      directive =
          new Directive.ReviewVerdict(
              id,
              Directive.Verdict.valueOf(verdict),
              body.reason(),
              ApprovalNeed.fromWire(body.approval()));
    } else {
      throw new IllegalArgumentException(
          "verdict must be ALLOW, DENY, REQUIRE_APPROVAL or NO_OPINION");
    }
    claim(channel, "verdict", id);
    channel.offer(directive);
    return Mono.just(ApiResponse.success(202, "Verdict accepted", null));
  }

  /**
   * Answers a delegation.
   *
   * @param exchange the request
   * @param id the delegation id
   * @param body the answer
   * @return accepted
   */
  @PostMapping("/delegations/{id}")
  @Operation(summary = "Answer a delegation")
  public Mono<ApiResponse<Void>> delegation(
      final ServerWebExchange exchange,
      @PathVariable final String id,
      @RequestBody final AnswerBody body) {
    final AgentHub.Channel channel = channel(supervisor(exchange));
    claim(channel, "answer", id);
    channel.offer(
        new Directive.DelegationAnswer(id, body.answer() == null ? Map.of() : body.answer()));
    return Mono.just(ApiResponse.success(202, "Answer accepted", null));
  }

  /** An answer is taken once, while its request is open; late, unknown or repeated is 409. */
  private static void claim(final AgentHub.Channel channel, final String use, final String id) {
    if (!channel.claimAnswer(use, id, Instant.now())) {
      throw new ConflictException(
          "No open request " + id + " for this supervisor, or it was answered before");
    }
  }

  private AgentHub.Channel channel(final String supervisor) {
    return hub.channel(supervisor)
        .orElseThrow(() ->
            new NotFoundException("Supervisor " + supervisor + " is not running an http engine"));
  }

  private static String supervisor(final ServerWebExchange exchange) {
    final Object id = exchange.getAttribute(AgentCredentialFilter.SUPERVISOR_ATTRIBUTE);
    if (id == null) {
      throw new IllegalStateException("The agent filter did not run");
    }
    return id.toString();
  }

  @SuppressWarnings("PMD.UseConcurrentHashMap")
  private static ExecutionControlCommand command(final Map<String, Object> raw) {
    final Map<String, Object> copy = new HashMap<>(raw);
    if (!(copy.get("executionId") instanceof String run) || run.isBlank()) {
      throw new IllegalArgumentException("A command needs an executionId");
    }
    final List<ExecutionControlCommand> mapped =
        SupervisorResultMapper.map(
                List.of(Map.of("commands", List.of(copy))),
                Set.copyOf(SupervisorCapabilities.commandNames()),
                run,
                1)
            .commands();
    if (mapped.isEmpty()) {
      throw new IllegalArgumentException("Not a command this API can send: " + raw.get("type"));
    }
    return mapped.get(0);
  }

  private static Cause cause(final @Nullable String text) {
    if (text == null || "initiative".equals(text)) {
      return Cause.initiative();
    }
    if (TICK.equals(text)) {
      return Cause.tick();
    }
    if (text.startsWith("event:")) {
      return Cause.event(text.substring("event:".length()));
    }
    if (text.startsWith("answers:")) {
      return Cause.answers(text.substring("answers:".length()));
    }
    throw new IllegalArgumentException(
        "cause must be event:<id>, answers:<id>, tick or initiative");
  }
}
