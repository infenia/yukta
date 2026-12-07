// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.plugin.control.ControlRequest;
import com.infenia.yukta.plugin.control.Decision;
import com.infenia.yukta.plugin.control.DelegationKind;
import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.Supervisor;
import com.infenia.yukta.plugin.control.TaskStatus;
import com.infenia.yukta.plugin.control.engine.Cause;
import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.EngineConfig;
import com.infenia.yukta.plugin.control.engine.EngineContext;
import com.infenia.yukta.plugin.control.engine.EngineDescriptor;
import com.infenia.yukta.plugin.control.engine.EngineReads;
import com.infenia.yukta.plugin.control.engine.Outcome;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.control.engine.SupervisorEngine;
import com.infenia.yukta.plugin.control.engine.SupervisorEngineFactory;
import com.infenia.yukta.service.review.ExecutionSupervisor;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

@SuppressWarnings({
  "PMD.ExcessiveImports",
  "PMD.TooManyMethods",
  "PMD.CouplingBetweenObjects",
  "PMD.AvoidDuplicateLiterals"
})
class EngineBackedSupervisorTest {

  private static final ExecutionControlCommand STOP =
      new ExecutionControlCommand.StopWorkflowCommand("x", "why");
  private static final ControlRequest REQUEST = new ControlRequest(STOP, "a", "s", "w");

  private static final Set<Signal.Kind> ALL = Set.of(Signal.Kind.values());

  private static SupervisorEngine engine(final Function<Flux<Signal>, Flux<Directive>> body) {
    return body::apply;
  }

  private static EngineBackedSupervisor supervisor(
      final SupervisorEngine engine, final boolean reviews) {
    return new EngineBackedSupervisor(
        "s1",
        "t",
        engine,
        reviews ? ALL : Set.of(Signal.Kind.EVENT),
        Duration.ofMillis(200),
        reads -> {},
        new EngineClock());
  }

  @Test
  void commandsComeOutAndOtherDirectivesAreIgnored() {
    final var sup =
        supervisor(
            engine(signals ->
                signals.flatMap(s ->
                    s instanceof Signal.Event
                        ? Flux.just(
                            new Directive.Command("k", STOP, Cause.initiative(), null, null),
                            new Directive.NoOpinion("nothing"),
                            new Directive.ReviewVerdict("nothing", Directive.Verdict.ALLOW, null))
                        : Flux.empty())),
            true);
    assertThat(sup.id()).isEqualTo("s1");
    assertThat(sup.engineType()).isEqualTo("t");
    final ExecutionEvent event =
        new ExecutionEvent.WorkflowStatusChanged(
            "x", "s", "w", TaskStatus.RUNNING, java.time.Instant.EPOCH);
    StepVerifier.create(sup.directives(Flux.just(event)).map(Directive.Command::command).take(1))
        .expectNext(STOP)
        .verifyComplete();
  }

  @Test
  @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
  void reviewWaitsForTheVerdict() {
    for (final Directive.Verdict verdict : Directive.Verdict.values()) {
      final var sup =
          supervisor(
              engine(signals ->
                  signals
                      .ofType(Signal.Review.class)
                      .map(r -> (Directive) new Directive.ReviewVerdict(r.id(), verdict, null))),
              true);
      sup.directives(Flux.never()).subscribe();
      final Decision decision = sup.review(REQUEST).block(Duration.ofSeconds(5));
      assertThat(decision.allowed()).isEqualTo(verdict == Directive.Verdict.ALLOW);
      assertThat(decision.approval() != null)
          .isEqualTo(verdict == Directive.Verdict.REQUIRE_APPROVAL);
      sup.close();
    }
  }

  @Test
  void noOpinionAllowsAndSilenceTimesOutForTheReviewer() {
    final var asked =
        supervisor(
            engine(signals ->
                signals
                    .ofType(Signal.Review.class)
                    .map(r -> (Directive) new Directive.NoOpinion(r.id()))),
            true);
    asked.directives(Flux.never()).subscribe();
    assertThat(asked.review(REQUEST).block(Duration.ofSeconds(5))).isEqualTo(Decision.ALLOW);
    final var silent =
        supervisor(engine(signals -> signals.thenMany(Flux.<Directive>never())), true);
    silent.directives(Flux.never()).subscribe();
    // the reviewer turns the timeout into a refusal (a stop is still let through)
    StepVerifier.create(silent.review(REQUEST)).expectError(TimeoutException.class).verify();
  }

  @Test
  void attachmentsOfOneSupervisorNeverMintTheSameReviewId() {
    final Sinks.Many<String> ids = Sinks.many().replay().all();
    final SupervisorEngine recording =
        engine(signals ->
            signals
                .ofType(Signal.Review.class)
                .doOnNext(r -> ids.tryEmitNext(r.id()))
                .thenMany(Flux.<Directive>never()));
    final var first = supervisor(recording, true);
    final var second = supervisor(recording, true);
    first.directives(Flux.never()).subscribe();
    second.directives(Flux.never()).subscribe();
    first.review(REQUEST).subscribe(d -> {}, e -> {});
    second.review(REQUEST).subscribe(d -> {}, e -> {});
    final List<String> minted = ids.asFlux().take(2).collectList().block(Duration.ofSeconds(5));
    assertThat(minted).doesNotHaveDuplicates();
  }

  @Test
  void anEngineThatDoesNotReviewIsNotAsked() {
    final var sup = supervisor(engine(signals -> Flux.never()), false);
    assertThat(sup.review(REQUEST).block()).isEqualTo(Decision.ALLOW);
  }

  @Test
  void anEngineReadsWhatItWasGivenAfterTheSupervisorIsAttached() {
    final EngineReads[] given = {null};
    final var sup =
        new EngineBackedSupervisor(
            "s1",
            "t",
            engine(signals -> Flux.never()),
            Set.of(),
            Duration.ofMillis(10),
            reads -> given[0] = reads,
            new EngineClock());
    sup.readsFrom(EngineReads.NONE);
    assertThat(given[0]).isSameAs(EngineReads.NONE);
  }

  @Test
  void replayShowsTheEngineTheTimeOfEachEvent() {
    final EngineClock clock = new EngineClock();
    final List<java.time.Instant> seen = new java.util.ArrayList<>();
    final var sup =
        new EngineBackedSupervisor(
            "s1",
            "t",
            engine(
                signals -> signals.doOnNext(s -> seen.add(clock.instant())).thenMany(Flux.empty())),
            ALL,
            Duration.ofMillis(10),
            reads -> {},
            clock);
    assertThat(clock.instant()).isAfter(java.time.Instant.EPOCH);
    StepVerifier.create(
            sup.replay(
                Flux.just(
                    new ExecutionEvent.WorkflowStatusChanged(
                        "e", "s", "w", TaskStatus.RUNNING, java.time.Instant.EPOCH))))
        .verifyComplete();
    assertThat(seen).containsExactly(java.time.Instant.EPOCH);
  }

  @Test
  void theFactoryMakesTheSupervisorFromTheEngine() {
    final boolean[] closed = {false};
    final SupervisorEngineFactory engines =
        new SupervisorEngineFactory() {
          @Override
          public String type() {
            return "t";
          }

          @Override
          public EngineDescriptor describe() {
            return new EngineDescriptor("T", "d", Set.of(Signal.Kind.REVIEW), false);
          }

          @Override
          public List<com.infenia.yukta.plugin.core.ConfigField> getConfigSchema() {
            return List.of();
          }

          @Override
          public void validate(final EngineConfig config) {
            if (config.settings().containsKey("bad")) {
              throw new IllegalArgumentException("bad");
            }
          }

          @Override
          public SupervisorEngine create(final EngineConfig config, final EngineContext ctx) {
            return new SupervisorEngine() {
              @Override
              public Flux<Directive> run(final Flux<Signal> signals) {
                return ctx.ticks(Duration.ofMillis(10))
                    .map(t -> new Directive.Command("k", STOP, Cause.tick(), null, null));
              }

              @Override
              public void close() {
                closed[0] = true;
              }
            };
          }
        };
    final var factory = new EngineSupervisorFactory(engines, Duration.ofSeconds(5));
    assertThat(factory.type()).isEqualTo("t");
    assertThat(factory.getConfigSchema()).isEmpty();
    assertThat(factory.describe().displayName()).isEqualTo("T");
    factory.validate(new Supervisor("a", "t", Map.of(), false));
    final var sup = factory.create(new Supervisor("a", "t", Map.of(), false));
    StepVerifier.create(sup.directives(Flux.never()).map(Directive.Command::command).take(1))
        .expectNext(STOP)
        .verifyComplete();
    sup.close();
    assertThat(closed[0]).isTrue();
    final Sinks.Many<String> unused = Sinks.many().unicast().onBackpressureBuffer();
    assertThat(unused).isNotNull();
  }

  @Test
  void reviewsBeyondTheCapFailSoTheReviewerRefusesThem() {
    final var sup =
        new EngineBackedSupervisor(
            "s1",
            "t",
            engine(signals -> signals.thenMany(Flux.<Directive>never())),
            ALL,
            Duration.ofSeconds(30),
            reads -> {},
            new EngineClock());
    sup.directives(Flux.never()).subscribe();
    for (int i = 0; i < EngineBackedSupervisor.MAX_OPEN_REVIEWS; i++) {
      sup.review(REQUEST).subscribe();
    }
    // the next one is not even asked, and never let through unreviewed
    StepVerifier.create(sup.review(REQUEST))
        .expectErrorMessage("too many open reviews")
        .verify(Duration.ofSeconds(2));
  }

  @Test
  void anEngineThatDisconnectsMidReviewLeavesTheReviewToTimeOut() {
    final var sup =
        supervisor(
            engine(signals ->
                signals
                    .ofType(Signal.Review.class)
                    .take(1)
                    .flatMap(r -> Flux.<Directive>error(new IllegalStateException("gone")))),
            true);
    sup.directives(Flux.never()).subscribe(d -> {}, e -> {});
    // the engine failed after it saw the review; nobody answers, and the review times out
    StepVerifier.create(sup.review(REQUEST))
        .expectError(TimeoutException.class)
        .verify(Duration.ofSeconds(5));
  }

  @Test
  void reviewsReachAnEngineThatWasRestarted() {
    final var runs = new java.util.concurrent.atomic.AtomicInteger();
    final var sup =
        supervisor(
            engine(signals ->
                runs.getAndIncrement() == 0
                    ? Flux.<Directive>error(new IllegalStateException("first run fails"))
                    : signals
                        .ofType(Signal.Review.class)
                        .map(r ->
                            (Directive)
                                new Directive.ReviewVerdict(r.id(), Directive.Verdict.DENY, "no"))),
            true);
    sup.directives(Flux.never()).subscribe(d -> {}, e -> {});
    // the host resubscribes after a failure; the review signals must still arrive
    sup.directives(Flux.never()).subscribe();
    assertThat(sup.review(REQUEST).block(Duration.ofSeconds(5))).isEqualTo(Decision.deny("no"));
  }

  @Test
  void reviewsAskedAtTheSameTimeAllReachTheEngine() {
    final var sup =
        supervisor(
            engine(signals ->
                signals
                    .ofType(Signal.Review.class)
                    .map(r ->
                        (Directive)
                            new Directive.ReviewVerdict(r.id(), Directive.Verdict.DENY, "no"))),
            true);
    sup.directives(Flux.never()).subscribe();
    StepVerifier.create(
            Flux.range(0, 400)
                .flatMap(
                    n ->
                        Mono.defer(() -> sup.review(REQUEST))
                            .subscribeOn(reactor.core.scheduler.Schedulers.parallel()),
                    50))
        .expectNextCount(400)
        .expectComplete()
        .verify(Duration.ofSeconds(20));
  }

  @Test
  void verdictThatNeedsApprovalKeepsItsSettings() {
    final var need =
        new com.infenia.yukta.plugin.control.ApprovalNeed(
            com.infenia.yukta.plugin.input.InputRisk.LOW, "ops", Duration.ofMinutes(3));
    final var sup =
        supervisor(
            engine(signals ->
                signals
                    .ofType(Signal.Review.class)
                    .map(r ->
                        (Directive)
                            new Directive.ReviewVerdict(
                                r.id(), Directive.Verdict.REQUIRE_APPROVAL, "look", need))),
            true);
    sup.directives(Flux.never()).subscribe();
    assertThat(sup.review(REQUEST).block(Duration.ofSeconds(5)))
        .isEqualTo(Decision.requireApproval("look", need));
  }

  @Test
  void answersToNoOpenReviewAndOtherDirectivesChangeNothing() {
    final var sup =
        new EngineBackedSupervisor(
            "s1",
            "t",
            engine(signals ->
                Flux.<Directive>just(
                    new Directive.ReviewVerdict("gone", Directive.Verdict.DENY, null),
                    new Directive.NoOpinion("gone"),
                    new Directive.Command("k", STOP, Cause.tick(), "why", null))),
            Set.of());
    StepVerifier.create(sup.directives(Flux.never()).take(1))
        .assertNext(command -> assertThat(command.command()).isEqualTo(STOP))
        .verifyComplete();
    assertThat(sup.id()).isEqualTo("s1");
  }

  @Test
  void startedCarriesWhatTheSupervisorOwnsHoldsAndTheCursorThenSaysResubscribe() {
    final List<Signal.Started> starts = new java.util.concurrent.CopyOnWriteArrayList<>();
    final var sup =
        supervisor(
            engine(signals ->
                signals
                    .ofType(Signal.Started.class)
                    .doOnNext(starts::add)
                    .thenMany(Flux.<Directive>never())),
            true);
    sup.readsFrom(
        new EngineReads() {
          @Override
          public Flux<RunView> executions(final TaskStatus status, final int limit) {
            return Flux.just(new RunView("s", "run1", "w", TaskStatus.RUNNING, null));
          }

          @Override
          public Flux<com.infenia.yukta.plugin.input.InputRequest> openInputs(final int limit) {
            return Flux.error(new IllegalStateException("store down"));
          }

          @Override
          public Flux<String> held() {
            return Flux.just("run1");
          }
        });
    sup.directives(Flux.never()).subscribe();
    sup.directives(Flux.never()).subscribe();

    assertThat(starts).hasSize(2);
    assertThat(starts.get(0).reason()).isEqualTo("first");
    assertThat(starts.get(0).executions()).containsExactly("run1");
    assertThat(starts.get(0).held()).containsExactly("run1");
    // a read that fails leaves its part empty instead of failing the start
    assertThat(starts.get(0).openInputs()).isEmpty();
    assertThat(starts.get(0).cursor().value()).matches("e\\d+");
    assertThat(starts.get(1).reason()).isEqualTo("resubscribe");
  }

  @Test
  void theDefaultReadsHoldNothing() {
    StepVerifier.create(EngineReads.NONE.held()).verifyComplete();
  }

  @Test
  void parentEngineIsAskedAndAnswersConsultation() {
    final var parent =
        supervisor(
            engine(signals ->
                signals
                    .ofType(Signal.Delegated.class)
                    .map(d -> new Directive.DelegationAnswer(d.id(), Map.of("ok", true)))),
            true);
    final var directives = parent.directives(Flux.never()).subscribe();
    try {
      StepVerifier.create(
              parent.consulted(
                  "child", DelegationKind.CONSULT, Map.of("q", 1), Duration.ofSeconds(2)))
          .expectNext(Map.of("ok", true))
          .verifyComplete();
    } finally {
      directives.dispose();
    }
  }

  @Test
  void parentThatDeclinesOrIsSlowGivesNoAnswer() {
    final var declines =
        supervisor(
            engine(signals ->
                signals
                    .ofType(Signal.Delegated.class)
                    .map(d -> (Directive) new Directive.NoOpinion(d.id()))),
            true);
    final var slow = supervisor(engine(signals -> signals.thenMany(Flux.never())), true);
    final var first = declines.directives(Flux.never()).subscribe();
    final var second = slow.directives(Flux.never()).subscribe();
    try {
      StepVerifier.create(
              declines.consulted("c", DelegationKind.CONSULT, Map.of(), Duration.ofSeconds(2)))
          .verifyComplete();
      StepVerifier.create(
              slow.consulted("c", DelegationKind.CONSULT, Map.of(), Duration.ofMillis(100)))
          .verifyComplete();
    } finally {
      first.dispose();
      second.dispose();
    }
  }

  @Test
  void anOutcomeReachesTheEngineAsResult() {
    final Sinks.Many<Signal> seen = Sinks.many().replay().all();
    final var sup =
        supervisor(
            engine(
                signals -> signals.doOnNext(seen::tryEmitNext).thenMany(Flux.<Directive>empty())),
            true);
    final var run = sup.directives(Flux.never()).subscribe();
    try {
      sup.outcome(new Signal.Result("k1", Outcome.REJECTED, "not-allowed: no", "x1"));
      StepVerifier.create(seen.asFlux().ofType(Signal.Result.class).take(1))
          .assertNext(result -> {
            assertThat(result.key()).isEqualTo("k1");
            assertThat(result.outcome()).isEqualTo(Outcome.REJECTED);
          })
          .expectComplete()
          .verify(Duration.ofSeconds(5));
    } finally {
      run.dispose();
    }
  }

  @Test
  void questionOfTheEngineComesBackAsConsultedWithItsKey() {
    final Sinks.Many<Signal> seen = Sinks.many().replay().all();
    final var child =
        supervisor(
            engine(signals ->
                Flux.merge(
                    signals.doOnNext(seen::tryEmitNext).then(Mono.<Directive>empty()),
                    Flux.just(
                        new Directive.Delegate(DelegationKind.CONSULT, Map.of("q", "x"), "q1")))),
            true);
    child.consultWith((kind, payload) -> Mono.just(Map.of("boss", Map.of("a", 1))));
    final var run = child.directives(Flux.never()).subscribe();
    try {
      StepVerifier.create(seen.asFlux().ofType(Signal.Consulted.class).take(1))
          .assertNext(c -> {
            assertThat(c.id()).isEqualTo("q1");
            assertThat(c.answers()).isEqualTo(Map.of("boss", Map.of("a", 1)));
            assertThat(c.kind()).isEqualTo(Signal.Kind.CONSULTED);
          })
          .verifyComplete();
    } finally {
      run.dispose();
    }
  }

  @Test
  void questionWithNoWayToAskIsDropped() {
    final var child =
        supervisor(
            engine(signals ->
                Flux.<Directive>just(new Directive.Delegate(DelegationKind.CONSULT, Map.of()))
                    .concatWith(Flux.never())),
            true);
    StepVerifier.create(child.directives(Flux.never()).take(Duration.ofMillis(200)))
        .verifyComplete();
  }

  @Test
  void anEngineThatDiesWhileReviewIsOpenLeavesTheReviewToTimeOutAndNeverAllowsIt() {
    final var sup =
        supervisor(
            engine(signals ->
                signals
                    .ofType(Signal.Review.class)
                    .<Directive>flatMap(
                        r -> Flux.error(new IllegalStateException("connection lost")))),
            true);
    final var run = sup.directives(Flux.never()).subscribe(d -> {}, e -> {});
    try {
      StepVerifier.create(sup.review(REQUEST)).expectError(TimeoutException.class).verify();
    } finally {
      run.dispose();
    }
  }

  @Test
  void anAnswerToAnUnknownDelegationChangesNothingAndKeylessQuestionGetsAnId() {
    final Sinks.Many<Signal> seen = Sinks.many().replay().all();
    final var child =
        supervisor(
            engine(signals ->
                Flux.merge(
                    signals.doOnNext(seen::tryEmitNext).then(Mono.<Directive>empty()),
                    Flux.<Directive>just(
                        new Directive.DelegationAnswer("nobody", Map.of("x", 1)),
                        new Directive.NoOpinion("nobody"),
                        new Directive.Delegate(DelegationKind.CONSULT, Map.of())))),
            true);
    child.consultWith((kind, payload) -> Mono.just(Map.of()));
    final var run = child.directives(Flux.never()).subscribe();
    try {
      StepVerifier.create(seen.asFlux().ofType(Signal.Consulted.class).take(1))
          .assertNext(c -> assertThat(c.id()).startsWith("c"))
          .verifyComplete();
    } finally {
      run.dispose();
    }
  }

  @Test
  void tooManyOpenConsultationsAreRefusedWithNoAnswer() {
    final var parent = supervisor(engine(signals -> signals.thenMany(Flux.never())), true);
    final var run = parent.directives(Flux.never()).subscribe();
    try {
      for (int i = 0; i < EngineBackedSupervisor.MAX_OPEN_REVIEWS; i++) {
        parent.consulted("c", DelegationKind.CONSULT, Map.of(), Duration.ofSeconds(30)).subscribe();
      }
      StepVerifier.create(
              parent.consulted("c", DelegationKind.CONSULT, Map.of(), Duration.ofSeconds(30)))
          .verifyComplete();
    } finally {
      run.dispose();
    }
  }

  @Test
  void anEngineGetsOnlyTheSignalsItDeclares() {
    final List<Signal> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
    final var sup =
        supervisor(engine(signals -> signals.doOnNext(seen::add).thenMany(Flux.empty())), false);
    final ExecutionEvent event =
        new ExecutionEvent.WorkflowStatusChanged(
            "x", "s", "w", TaskStatus.RUNNING, java.time.Instant.EPOCH);
    sup.directives(Flux.just(event).concatWith(Flux.never())).subscribe();

    sup.outcome(new Signal.Result("k", Outcome.APPLIED, null, "x"));
    sup.bindTo("a1");

    assertThat(seen).singleElement().isInstanceOf(Signal.Event.class);
  }

  @Test
  void replayEndsWithTheEventsAndTellsTheEngineNothingElse() {
    final var sup =
        supervisor(
            engine(signals ->
                signals.map(
                    s -> new Directive.Command(s.kind().name(), STOP, Cause.tick(), null, null))),
            true);
    final ExecutionEvent event =
        new ExecutionEvent.WorkflowStatusChanged(
            "x", "s", "w", TaskStatus.RUNNING, java.time.Instant.EPOCH);

    StepVerifier.create(sup.replay(Flux.just(event))).expectNextCount(1).verifyComplete();
  }

  @Test
  void anEngineOfTheServerLearnsItsAttachment() {
    final AttachedEngine attached = org.mockito.Mockito.mock(AttachedEngine.class);

    supervisor(attached, false).bindTo("a1");

    org.mockito.Mockito.verify(attached).bindTo("a1");
  }

  @Test
  void signalThatCannotBeHandedOverIsDropped() throws InterruptedException {
    final var busy = new java.util.concurrent.CountDownLatch(1);
    final var release = new java.util.concurrent.CountDownLatch(1);
    final var seen = new java.util.concurrent.atomic.AtomicInteger();
    final var sup =
        supervisor(
            engine(signals ->
                signals
                    .ofType(Signal.Result.class)
                    .doOnNext(s -> {
                      seen.incrementAndGet();
                      busy.countDown();
                      awaitQuietly(release);
                    })
                    .thenMany(Flux.empty())),
            true);
    sup.directives(Flux.never()).subscribe();
    final Signal.Result result = new Signal.Result("k", Outcome.APPLIED, null, "x");
    final Thread first = Thread.ofPlatform().start(() -> sup.outcome(result));
    busy.await();
    // the first still holds the sink: the second waits its second, then gives up
    sup.outcome(result);
    release.countDown();
    first.join();
    assertThat(seen).hasValue(1);
  }

  @Test
  void supervisorOfPlainEngineTakesNoReadsAndHasNoOpinion() {
    final var sup =
        new EngineBackedSupervisor(
            "s1", "t", engine(signals -> Flux.never()), Set.of(Signal.Kind.EVENT));
    sup.readsFrom(EngineReads.NONE);
    StepVerifier.create(sup.consulted("c", DelegationKind.CONSULT, Map.of(), Duration.ofMillis(10)))
        .verifyComplete();
  }

  @Test
  void parentWithTooManyOpenQuestionsGivesNoAnswer() {
    final var parent = supervisor(engine(signals -> signals.thenMany(Flux.never())), true);
    parent.directives(Flux.never()).subscribe();
    for (int i = 0; i < EngineBackedSupervisor.MAX_OPEN_REVIEWS; i++) {
      parent.consulted("c", DelegationKind.CONSULT, Map.of(), Duration.ofSeconds(30)).subscribe();
    }
    StepVerifier.create(
            parent.consulted("c", DelegationKind.CONSULT, Map.of(), Duration.ofSeconds(30)))
        .expectComplete()
        .verify(Duration.ofSeconds(5));
  }

  @Test
  void supervisorWithoutOptionalPartsAllowsAndIgnoresWhatItIsGiven() {
    final ExecutionSupervisor plain =
        new ExecutionSupervisor() {
          @Override
          @SuppressWarnings("PMD.ShortMethodName")
          public String id() {
            return "p";
          }

          @Override
          public String engineType() {
            return "t";
          }

          @Override
          public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
            return Flux.empty();
          }
        };
    plain.readsFrom(EngineReads.NONE);
    plain.close();
    assertThat(plain.review(REQUEST).block()).isEqualTo(Decision.ALLOW);
  }

  private static void awaitQuietly(final java.util.concurrent.CountDownLatch latch) {
    try {
      latch.await();
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
