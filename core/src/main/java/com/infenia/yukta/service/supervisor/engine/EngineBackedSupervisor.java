// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.engine;

import com.infenia.yukta.plugin.control.ApprovalNeed;
import com.infenia.yukta.plugin.control.ControlRequest;
import com.infenia.yukta.plugin.control.Decision;
import com.infenia.yukta.plugin.control.DelegationKind;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.engine.Cursor;
import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.EngineReads;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.control.engine.SupervisorEngine;
import com.infenia.yukta.service.review.Consultant;
import com.infenia.yukta.service.review.ExecutionSupervisor;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Runs a {@link SupervisorEngine} as an {@link ExecutionSupervisor}: execution events become {@link
 * Signal.Event}s, a review becomes a {@link Signal.Review} and waits for the engine's verdict, and
 * a {@link Directive.Command} is emitted as the supervisor's command. The host then applies the
 * usual scope, capability, rate and dry-run checks to it.
 */
@Slf4j
@SuppressWarnings({"PMD.TooManyMethods", "PMD.CouplingBetweenObjects"})
public final class EngineBackedSupervisor implements ExecutionSupervisor {

  private static final Duration REVIEW_TIMEOUT = Duration.ofSeconds(5);

  /** How long a signal may wait for another thread that is handing one over. */
  private static final Duration HANDOVER = Duration.ofSeconds(1);

  private static final long RETRY_NANOS = 10_000;

  /** Most reviews waiting for the engine at once; more are treated as unanswered. */
  public static final int MAX_OPEN_REVIEWS = 100;

  /** The most executions and input requests a {@code Started} snapshot lists. */
  public static final int SNAPSHOT_ROWS = 200;

  private final String supervisorId;
  private final String type;
  private final SupervisorEngine engine;
  private final Set<Signal.Kind> drivers;
  private final Duration reviewTimeout;
  private final Map<String, Sinks.One<Decision>> pending = new ConcurrentHashMap<>();
  private final Sinks.Many<Signal> asked =
      Sinks.many().multicast().onBackpressureBuffer(MAX_OPEN_REVIEWS, false);
  private final Map<String, Sinks.One<Map<String, Object>>> delegations = new ConcurrentHashMap<>();
  private final java.util.concurrent.atomic.AtomicReference<Consultant> consultant =
      new java.util.concurrent.atomic.AtomicReference<>();
  // one counter for every instance: the attachments of a supervisor share one agent channel, so
  // their review, delegation and event ids must not repeat (a verdict for one would answer another)
  private static final AtomicLong SEQ = new AtomicLong();
  private final Consumer<EngineReads> readsSink;
  private final EngineClock clock;
  private final java.util.concurrent.atomic.AtomicReference<EngineReads> reads =
      new java.util.concurrent.atomic.AtomicReference<>(EngineReads.NONE);
  private final java.util.concurrent.atomic.AtomicBoolean startedOnce =
      new java.util.concurrent.atomic.AtomicBoolean();

  /**
   * Creates the supervisor.
   *
   * @param id the supervisor id
   * @param type the engine type
   * @param engine its decision maker
   * @param drivers the signals the engine takes: without {@code REVIEW} every command is allowed
   *     without asking, without {@code DELEGATED} it has no opinion, and without {@code STARTED} it
   *     gets no snapshot
   */
  public EngineBackedSupervisor(
      final String id,
      final String type,
      final SupervisorEngine engine,
      final Set<Signal.Kind> drivers) {
    this(id, type, engine, drivers, REVIEW_TIMEOUT, reads -> {}, new EngineClock());
  }

  /* default */ EngineBackedSupervisor(
      final String id,
      final String type,
      final SupervisorEngine engine,
      final Set<Signal.Kind> drivers,
      final Duration reviewTimeout,
      final Consumer<EngineReads> readsSink,
      final EngineClock clock) {
    this.supervisorId = id;
    this.type = type;
    this.engine = engine;
    this.drivers = Set.copyOf(drivers);
    this.reviewTimeout = reviewTimeout;
    this.readsSink = readsSink;
    this.clock = clock;
  }

  @Override
  @SuppressWarnings("PMD.ShortMethodName")
  public String id() {
    return supervisorId;
  }

  @Override
  public String engineType() {
    return type;
  }

  @Override
  public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
    final Flux<Signal> signals =
        drivers.contains(Signal.Kind.STARTED)
            // the snapshot comes first; what happens while it is read is in it or comes after it
            ? Flux.concat(started(), live(events))
            : live(events);
    return engine
        .run(signals)
        .flatMap(directive ->
            switch (directive) {
              case Directive.Command command -> Mono.just(command);
              case Directive.ReviewVerdict verdict -> answer(verdict);
              case Directive.NoOpinion none -> answer(none);
              case Directive.DelegationAnswer reply -> answer(reply);
              case Directive.Delegate question -> pass(question);
            });
  }

  private Flux<Signal> live(final Flux<ExecutionEvent> events) {
    return Flux.merge(events.map(this::event), asked.asFlux());
  }

  /**
   * What the engine would do about past events. Nothing is asked or told, so it ends with them
   * unless the engine runs a timer. The engine's clock shows the time of each event.
   *
   * @param events the events
   * @return the commands
   */
  public Flux<Directive.Command> replay(final Flux<ExecutionEvent> events) {
    return engine
        .run(events.doOnNext(event -> clock.replay(event.timestamp())).map(this::event))
        .ofType(Directive.Command.class);
  }

  /**
   * The snapshot an engine starts from: what it owns now, the open inputs, what it holds and the
   * cursor of the newest event, so a level-triggered engine never depends on one missed event.
   */
  private Mono<Signal> started() {
    return Mono.defer(() -> {
      final String reason = startedOnce.getAndSet(true) ? "resubscribe" : "first";
      final Cursor cursor = new Cursor("e" + SEQ.get());
      final EngineReads now = reads.get();
      return Mono.zip(
              now.executions(null, SNAPSHOT_ROWS)
                  .map(EngineReads.RunView::executionId)
                  .collectList()
                  .onErrorReturn(List.of()),
              now.openInputs(SNAPSHOT_ROWS)
                  .map(com.infenia.yukta.plugin.input.InputRequest::id)
                  .collectList()
                  .onErrorReturn(List.of()),
              now.held().collectList().onErrorReturn(List.of()))
          .map(all ->
              (Signal) new Signal.Started(reason, cursor, all.getT1(), all.getT2(), all.getT3()));
    });
  }

  /**
   * Hands a signal to the engine. Reviews, delegations and outcomes come from many threads at once,
   * and the sink refuses a concurrent emission, so one waits for the other instead of being lost.
   */
  private void ask(final Signal signal) {
    // not emitNext: on an overflow that ends the sink, and with it every later review
    final long giveUp = System.nanoTime() + HANDOVER.toNanos();
    Sinks.EmitResult result = asked.tryEmitNext(signal);
    while (result == Sinks.EmitResult.FAIL_NON_SERIALIZED && System.nanoTime() < giveUp) {
      LockSupport.parkNanos(RETRY_NANOS);
      result = asked.tryEmitNext(signal);
    }
    if (result.isFailure()) {
      // closed, or the engine is too far behind: a request then counts as unanswered
      log.atWarn()
          .addKeyValue("supervisor", supervisorId)
          .addKeyValue("signal", signal.kind())
          .addKeyValue("result", result)
          .log("A signal did not reach the engine");
    }
  }

  private Signal event(final ExecutionEvent event) {
    final String n = "e" + SEQ.incrementAndGet();
    return new Signal.Event(n, new Cursor(n), event);
  }

  private Mono<Directive.Command> answer(final Directive.ReviewVerdict verdict) {
    final Sinks.One<Decision> sink = pending.get(verdict.answers());
    if (sink != null) {
      sink.tryEmitValue(
          switch (verdict.verdict()) {
            case ALLOW -> Decision.ALLOW;
            case DENY -> Decision.deny(reason(verdict.reason()));
            case REQUIRE_APPROVAL ->
                Decision.requireApproval(
                    reason(verdict.reason()),
                    verdict.approval() == null ? ApprovalNeed.DEFAULT : verdict.approval());
          });
    }
    return Mono.empty();
  }

  private Mono<Directive.Command> answer(final Directive.NoOpinion none) {
    final Sinks.One<Decision> sink = pending.get(none.answers());
    if (sink != null) {
      sink.tryEmitValue(Decision.ALLOW);
    }
    final Sinks.One<Map<String, Object>> open = delegations.get(none.answers());
    if (open != null) {
      open.tryEmitValue(Map.of());
    }
    return Mono.empty();
  }

  private Mono<Directive.Command> answer(final Directive.DelegationAnswer reply) {
    final Sinks.One<Map<String, Object>> sink = delegations.get(reply.answers());
    if (sink != null) {
      sink.tryEmitValue(reply.answer());
    }
    return Mono.empty();
  }

  /** The engine passes a question up: the parents' answers come back as a {@code Consulted}. */
  private Mono<Directive.Command> pass(final Directive.Delegate question) {
    final Consultant ask = consultant.get();
    if (ask == null) {
      return Mono.empty();
    }
    final String id = question.key() == null ? "c" + SEQ.incrementAndGet() : question.key();
    return ask.consult(question.kind(), question.payload())
        .onErrorReturn(Map.of())
        .doOnNext(answers -> ask(new Signal.Consulted(id, question.kind(), answers)))
        .then(Mono.empty());
  }

  /**
   * A child passes a question to this supervisor. The engine gets a {@link Signal.Delegated} and
   * answers it with a {@link Directive.DelegationAnswer}, or declines with a {@link
   * Directive.NoOpinion}.
   *
   * @param from the child supervisor
   * @param kind what is delegated
   * @param payload the question
   * @param timeout how long the engine has to answer
   * @return the answer, or empty when the engine declined, was too slow or is overloaded
   */
  public Mono<Map<String, Object>> consulted(
      final String from,
      final DelegationKind kind,
      final Map<String, Object> payload,
      final Duration timeout) {
    if (!drivers.contains(Signal.Kind.DELEGATED) || delegations.size() >= MAX_OPEN_REVIEWS) {
      return Mono.empty();
    }
    final String id = "d" + SEQ.incrementAndGet();
    final Sinks.One<Map<String, Object>> sink = Sinks.one();
    delegations.put(id, sink);
    ask(new Signal.Delegated(id, kind, from, payload));
    return sink.asMono()
        .filter(answer -> !answer.isEmpty())
        .timeout(timeout, Mono.empty())
        .doFinally(done -> delegations.remove(id));
  }

  @Override
  @SuppressWarnings("PMD.CloseResource") // the engine itself, closed by close()
  public void bindTo(final String attachmentId) {
    if (engine instanceof AttachedEngine attached) {
      attached.bindTo(attachmentId);
    }
  }

  @Override
  public void outcome(final Signal.Result result) {
    if (drivers.contains(Signal.Kind.RESULT)) {
      ask(result);
    }
  }

  @Override
  public void consultWith(final Consultant given) {
    consultant.set(given);
  }

  private static String reason(final String reason) {
    return reason == null ? "no reason given" : reason;
  }

  @Override
  public Mono<Decision> review(final ControlRequest request) {
    if (!drivers.contains(Signal.Kind.REVIEW)) {
      return Mono.just(Decision.ALLOW);
    }
    if (pending.size() >= MAX_OPEN_REVIEWS) {
      // an error, not an answer: the reviewer refuses it (a stop is still let through)
      return Mono.error(new IllegalStateException("too many open reviews"));
    }
    final String reviewId = "r" + SEQ.incrementAndGet();
    final Sinks.One<Decision> sink = Sinks.one();
    pending.put(reviewId, sink);
    ask(new Signal.Review(reviewId, request, reviewTimeout));
    return sink.asMono().timeout(reviewTimeout).doFinally(done -> pending.remove(reviewId));
  }

  @Override
  public void readsFrom(final EngineReads given) {
    reads.set(given);
    readsSink.accept(given);
  }

  @Override
  public void close() {
    asked.tryEmitComplete();
    engine.close();
  }
}
