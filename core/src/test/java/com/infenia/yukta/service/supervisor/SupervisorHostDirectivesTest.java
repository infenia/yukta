// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor;

import static com.infenia.yukta.service.supervisor.SupervisorTestSupport.providerOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.plugin.control.ExecutionControlCommand.PauseWorkflowCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.control.SupervisorAttachment;
import com.infenia.yukta.plugin.control.SupervisorCapabilities;
import com.infenia.yukta.plugin.control.SupervisorScope;
import com.infenia.yukta.plugin.control.engine.Cause;
import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.Outcome;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.service.control.directive.CommandTarget;
import com.infenia.yukta.service.control.directive.DirectiveDispatcher;
import com.infenia.yukta.service.log.InMemoryExecutionLogStore;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import com.infenia.yukta.service.review.TestSupervisor;
import com.infenia.yukta.service.supervisor.engine.SupervisorQueries;
import com.infenia.yukta.testing.Fixtures;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Commands of an engine pass the directive gate before they are applied. */
@SuppressWarnings({
  "PMD.AvoidDuplicateLiterals",
  "PMD.ExcessiveImports",
  "PMD.TooManyMethods",
  "PMD.TooManyStaticImports",
  "PMD.UnitTestShouldIncludeAssert"
})
class SupervisorHostDirectivesTest {

  private final DirectiveDispatcher dispatcher = mock(DirectiveDispatcher.class);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final ExecutionEventFeed feed = new ExecutionEventFeed();
  private final SupervisorHost host =
      SupervisorHostFixture.create(
          providerOf(), feed, dispatcher, new InMemoryExecutionLogStore(), meters, false, 20, 100);

  @AfterEach
  void tearDown() {
    host.stop();
  }

  private void attach(final SupervisorCapabilities capabilities, final Directive.Command... all) {
    attach(new SupervisorScope.Workflow("w", "s"), capabilities, all);
  }

  private void attach(
      final SupervisorScope scope,
      final SupervisorCapabilities capabilities,
      final Directive.Command... all) {
    when(dispatcher.dispatchOrdered(any())).thenReturn(Mono.empty());
    when(dispatcher.target(any())).thenReturn(Mono.just(new CommandTarget("s", "w", null)));
    final TestSupervisor supervisor =
        new TestSupervisor() {
          @Override
          @SuppressWarnings("PMD.ShortMethodName")
          public String id() {
            return "unused";
          }

          @Override
          public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
            return Flux.just(all).concatWith(events.then(Mono.empty()));
          }
        };
    host.attach(
        Fixtures.boundSupervisor(
            new SupervisorAttachment("eng", "p", scope, true), supervisor, false, capabilities));
  }

  private long count(final String outcome) {
    final var counter =
        meters.find("yukta.supervisor.commands").tags("id", "eng", "outcome", outcome).counter();
    return counter == null ? 0 : (long) counter.count();
  }

  private static Directive.Command command(
      final String key, final Cause cause, final String reason) {
    return new Directive.Command(key, new PauseWorkflowCommand("e1"), cause, reason, null);
  }

  private static SupervisorCapabilities pausing(final int perMinute) {
    return new SupervisorCapabilities(
        SupervisorCapabilities.ALL_COMMANDS,
        false,
        InputRisk.LOW,
        Set.of(),
        Set.of("run.pause"),
        perMinute);
  }

  @Test
  void anAnswerIsAppliedOnceEvenUnderAnotherKey() {
    attach(
        pausing(10),
        command("k1", Cause.answers("r1"), null),
        command("k2", Cause.answers("r1"), null));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("answer-repeated") == 1);
    assertThat(count("applied")).isEqualTo(1);
  }

  @Test
  void oneAnswerSentToTheRunsOfSelectorIsAppliedToEachOfThem() {
    // the agent API sends a selector as <key>#<execution>: together they are one answer
    attach(
        pausing(10),
        new Directive.Command(
            "k#e1", new PauseWorkflowCommand("e1"), Cause.answers("r1"), null, null),
        new Directive.Command(
            "k#e2", new PauseWorkflowCommand("e2"), Cause.answers("r1"), null, null),
        new Directive.Command(
            "other#e3", new PauseWorkflowCommand("e3"), Cause.answers("r1"), null, null));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("answer-repeated") == 1);
    assertThat(count("applied")).isEqualTo(2);
  }

  @Test
  void reactionIsAppliedAndRepeatedKeyOnlyOnce() {
    attach(
        pausing(10), command("k", Cause.event("e1"), null), command("k", Cause.event("e1"), null));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("applied") == 1);
    verify(dispatcher, times(1)).dispatchOrdered(any());
  }

  @Test
  void aKeyAppliedBeforeARestartIsNotAppliedAgainAfterIt() {
    when(dispatcher.dispatchOrdered(any())).thenReturn(Mono.empty());
    when(dispatcher.target(any())).thenReturn(Mono.just(new CommandTarget("s", "w", null)));
    final java.util.concurrent.atomic.AtomicInteger runs =
        new java.util.concurrent.atomic.AtomicInteger();
    final TestSupervisor failsOnce =
        new TestSupervisor() {
          @Override
          @SuppressWarnings("PMD.ShortMethodName")
          public String id() {
            return "unused";
          }

          @Override
          public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
            return runs.getAndIncrement() == 0
                ? Flux.just(command("k", Cause.event("e1"), null))
                    .concatWith(Flux.error(new IllegalStateException("engine broke")))
                : Flux.just(
                        command("k", Cause.event("e1"), null),
                        command("k2", Cause.event("e1"), null))
                    .concatWith(events.then(Mono.empty()));
          }
        };
    host.attach(
        Fixtures.boundSupervisor(
            new SupervisorAttachment("eng", "p", new SupervisorScope.Workflow("w", "s"), true),
            failsOnce,
            false,
            pausing(10)));

    // k2 comes last, so once it is decided the repeated k has been seen too
    await()
        .atMost(10, TimeUnit.SECONDS)
        .until(() -> host.decisions(null, 10).stream().anyMatch(d -> "k2".equals(d.key())));
    assertThat(count("applied")).isEqualTo(2);
    verify(dispatcher, times(2)).dispatchOrdered(any());
  }

  @Test
  void decisionShowsTheCauseKeyAndReasonOfItsDirective() {
    attach(pausing(10), command("k", Cause.event("e1"), "3 failures"));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("applied") == 1);
    assertThat(host.decisions(null, 10))
        .singleElement()
        .satisfies(d -> {
          assertThat(d.cause()).isEqualTo("event");
          assertThat(d.key()).isEqualTo("k");
          assertThat(d.because()).isEqualTo("3 failures");
          assertThat(d.nodeId()).isNull();
        });
  }

  /** A directive supervisor that also hears what became of its commands. */
  @FunctionalInterface
  private interface Listening extends TestSupervisor {}

  @Test
  void theEngineHearsTheOutcomeOfEachCommand() {
    when(dispatcher.dispatchOrdered(any())).thenReturn(Mono.empty());
    when(dispatcher.target(any())).thenReturn(Mono.just(new CommandTarget("s", "w", null)));
    final List<Signal.Result> heard = new java.util.concurrent.CopyOnWriteArrayList<>();
    final Listening supervisor =
        new Listening() {
          @Override
          @SuppressWarnings("PMD.ShortMethodName")
          public String id() {
            return "unused";
          }

          @Override
          public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
            return Flux.just(
                    command("ok", Cause.event("e1"), null), command("why", Cause.initiative(), " "))
                .concatWith(events.then(Mono.empty()));
          }

          @Override
          public void outcome(final Signal.Result result) {
            heard.add(result);
          }
        };
    host.attach(
        Fixtures.boundSupervisor(
            new SupervisorAttachment("eng", "p", new SupervisorScope.Workflow("w", "s"), true),
            supervisor,
            false,
            pausing(10)));

    await().atMost(3, TimeUnit.SECONDS).until(() -> heard.size() == 2);
    assertThat(heard)
        .extracting(Signal.Result::key, Signal.Result::outcome)
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple("ok", Outcome.APPLIED),
            org.assertj.core.groups.Tuple.tuple("why", Outcome.REJECTED));
    assertThat(heard)
        .filteredOn(result -> result.outcome() == Outcome.REJECTED)
        .singleElement()
        .satisfies(result -> assertThat(result.reason()).startsWith("reason-required"));
  }

  @Test
  void theEngineHearsForbiddenCommandAsRejectedWithItsOutcomeAsReason() {
    when(dispatcher.dispatchOrdered(any())).thenReturn(Mono.empty());
    when(dispatcher.target(any())).thenReturn(Mono.just(new CommandTarget("s", "w", null)));
    final List<Signal.Result> heard = new java.util.concurrent.CopyOnWriteArrayList<>();
    final Listening supervisor =
        new Listening() {
          @Override
          @SuppressWarnings("PMD.ShortMethodName")
          public String id() {
            return "unused";
          }

          @Override
          public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
            return Flux.just(command("nope", Cause.event("e1"), null))
                .concatWith(events.then(Mono.empty()));
          }

          @Override
          public void outcome(final Signal.Result result) {
            heard.add(result);
          }
        };
    host.attach(
        Fixtures.boundSupervisor(
            new SupervisorAttachment("eng", "p", new SupervisorScope.Workflow("w", "s"), true),
            supervisor,
            false,
            new SupervisorCapabilities(Set.of("run.resume"), false, InputRisk.LOW)));

    await().atMost(3, TimeUnit.SECONDS).until(() -> heard.size() == 1);
    assertThat(heard.getFirst().outcome()).isEqualTo(Outcome.REJECTED);
    assertThat(heard.getFirst().reason()).startsWith("not-allowed");
  }

  @Test
  void anInitiativeNeedsReason() {
    attach(pausing(10), command("k", Cause.initiative(), " "));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("reason-required") == 1);
    assertThat(count("applied")).isZero();
  }

  @Test
  void anInitiativeNeedsAnEntryInTheInitiativeList() {
    attach(
        new SupervisorCapabilities(SupervisorCapabilities.ALL_COMMANDS, false, InputRisk.LOW),
        command("k", Cause.tick(), "level check"));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("initiative-not-allowed") == 1);
  }

  @Test
  void initiativeIsLimitedPerMinute() {
    attach(
        pausing(1),
        command("a", Cause.initiative(), "one"),
        command("b", Cause.initiative(), "two"));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("initiative-rate-limited") == 1);
    assertThat(count("applied")).isEqualTo(1);
  }

  @Test
  void beanSupervisorOfDirectivesIsGatedToo() {
    when(dispatcher.dispatchOrdered(any())).thenReturn(Mono.empty());
    when(dispatcher.target(any())).thenReturn(Mono.just(new CommandTarget("s", "w", null)));
    final TestSupervisor bean =
        new TestSupervisor() {
          @Override
          @SuppressWarnings("PMD.ShortMethodName")
          public String id() {
            return "eng";
          }

          @Override
          public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
            return Flux.just(command("k", Cause.initiative(), null))
                .concatWith(events.then(Mono.empty()));
          }
        };
    final SupervisorHost beans =
        SupervisorHostFixture.create(
            providerOf(bean),
            new ExecutionEventFeed(),
            dispatcher,
            new InMemoryExecutionLogStore(),
            meters,
            false,
            20,
            100);
    beans.start();
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("reason-required") == 1);
    beans.stop();
  }

  private SupervisorQueries statusIs(final RunStatus status) {
    final SupervisorQueries queries = mock(SupervisorQueries.class);
    when(queries.statusOf("s", "e1")).thenReturn(Mono.just(status));
    @SuppressWarnings("unchecked")
    final org.springframework.beans.factory.ObjectProvider<SupervisorQueries> provider =
        mock(org.springframework.beans.factory.ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(queries);
    host.setQueries(provider);
    return queries;
  }

  @Test
  void commandWhoseIfStatusDoesNotMatchTheRunIsNotApplied() {
    statusIs(RunStatus.QUEUED);
    attach(
        pausing(10),
        new Directive.Command(
            "k", new PauseWorkflowCommand("e1"), Cause.event("e1"), null, RunStatus.RUNNING));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("precondition-failed") == 1);
    assertThat(count("applied")).isZero();
  }

  @Test
  void commandWhoseIfStatusMatchesIsAppliedAndPausedRunsAreHeld() {
    statusIs(RunStatus.RUNNING);
    attach(
        pausing(10),
        new Directive.Command(
            "k", new PauseWorkflowCommand("e1"), Cause.event("e1"), null, RunStatus.RUNNING));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("applied") == 1);
    assertThat(host.held("eng")).containsExactly("e1");
    assertThat(host.held("p")).containsExactly("e1");
  }

  @Test
  void runResumedBySomeoneElseOrEndedIsNoLongerHeld() {
    host.start();
    attach(
        pausing(10),
        new Directive.Command("k1", new PauseWorkflowCommand("e1"), Cause.event("x"), null, null),
        new Directive.Command("k2", new PauseWorkflowCommand("e2"), Cause.event("y"), null, null));
    await().atMost(3, TimeUnit.SECONDS).until(() -> host.held("eng").size() == 2);

    // a person resumes e1: the supervisor's pause no longer holds it
    feed.publish(
        new ExecutionEvent.ControlOutcome(
            "e1",
            "s",
            "w",
            "run.resume",
            "key:alice",
            true,
            null,
            Instant.now(),
            null,
            "OPERATOR"));
    // e2 ends
    feed.publish(
        new ExecutionEvent.WorkflowStatusChanged(
            "e2", "s", "w", RunStatus.CANCELLED, Instant.now()));
    await().atMost(3, TimeUnit.SECONDS).until(() -> host.held("eng").isEmpty());
  }

  @Test
  void ifStatusIsNotCheckedWithoutQueries() {
    attach(
        pausing(10),
        new Directive.Command(
            "k", new PauseWorkflowCommand("e1"), Cause.event("e1"), null, RunStatus.RUNNING));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("applied") == 1);
  }

  @Test
  void ifStatusIsNotCheckedForCommandOutsideAnySession() {
    final SupervisorQueries queries = statusIs(RunStatus.QUEUED);
    when(dispatcher.dispatchOrdered(any())).thenReturn(Mono.empty());
    when(dispatcher.target(any())).thenReturn(Mono.just(new CommandTarget(null, "w", null)));
    final TestSupervisor supervisor =
        new TestSupervisor() {
          @Override
          @SuppressWarnings("PMD.ShortMethodName")
          public String id() {
            return "unused";
          }

          @Override
          public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
            return Flux.just(
                    new Directive.Command(
                        "k",
                        new PauseWorkflowCommand("e1"),
                        Cause.event("e1"),
                        null,
                        RunStatus.RUNNING))
                .concatWith(events.then(Mono.empty()));
          }
        };
    host.attach(
        Fixtures.boundSupervisor(
            new SupervisorAttachment("eng", "p", new SupervisorScope.Workflow("w", null), true),
            supervisor,
            false,
            pausing(10)));
    await().atMost(3, TimeUnit.SECONDS).until(() -> count("applied") == 1);
    verify(queries, org.mockito.Mockito.never()).statusOf(any(), any());
  }

  @Test
  void keyIsForgottenAfterThousandNewerOnes() {
    final Directive.Command[] all = new Directive.Command[1002];
    for (int i = 0; i <= 1000; i++) {
      all[i] = command("k" + i, Cause.event("e1"), null);
    }
    all[1001] = command("k0", Cause.event("e1"), null);
    attach(new SupervisorScope.Session("elsewhere"), pausing(10), all);
    await().atMost(10, TimeUnit.SECONDS).until(() -> count("not-owned") == 1002);
  }

  @Test
  void detachingClosesAnEngine() {
    final boolean[] closed = {false};
    final class Closing implements TestSupervisor {
      @Override
      @SuppressWarnings("PMD.ShortMethodName")
      public String id() {
        return "unused";
      }

      @Override
      public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
        return Flux.never();
      }

      @Override
      public void close() {
        closed[0] = true;
      }
    }

    host.attach(
        Fixtures.boundSupervisor(
            new SupervisorAttachment("eng", "p", new SupervisorScope.Workflow("w", "s"), true),
            new Closing(),
            false,
            pausing(10)));
    assertThat(host.detach("eng")).isTrue();
    assertThat(closed[0]).isTrue();
  }

  @Test
  void anEngineThatFailsToCloseStillDetaches() {
    final class Failing implements TestSupervisor {
      @Override
      @SuppressWarnings("PMD.ShortMethodName")
      public String id() {
        return "unused";
      }

      @Override
      public Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
        return Flux.never();
      }

      @Override
      public void close() {
        throw new IllegalStateException("stuck");
      }
    }

    host.attach(
        Fixtures.boundSupervisor(
            new SupervisorAttachment("eng", "p", new SupervisorScope.Workflow("w", "s"), true),
            new Failing(),
            false,
            pausing(10)));
    assertThat(host.detach("eng")).isTrue();
  }

  @Test
  void pauseStaysHeldWhenTheOutcomeWasNotAppliedOrIsUnrelated() {
    host.start();
    attach(
        pausing(10),
        new Directive.Command("k1", new PauseWorkflowCommand("e1"), Cause.event("x"), null, null));
    await().atMost(3, TimeUnit.SECONDS).until(() -> host.held("eng").size() == 1);

    // a resume that was refused, a pause that was applied and a status that is not final
    feed.publish(
        new ExecutionEvent.ControlOutcome(
            "e1",
            "s",
            "w",
            "run.resume",
            "key:alice",
            false,
            "no",
            Instant.now(),
            null,
            "OPERATOR"));
    feed.publish(
        new ExecutionEvent.ControlOutcome(
            "e1", "s", "w", "run.pause", "key:alice", true, null, Instant.now(), null, "OPERATOR"));
    feed.publish(
        new ExecutionEvent.WorkflowStatusChanged("e1", "s", "w", RunStatus.RUNNING, Instant.now()));
    feed.publish(
        new ExecutionEvent.LogLine(
            "e1",
            "s",
            "w",
            "n",
            "hello",
            com.infenia.yukta.plugin.core.LogLevel.INFO,
            Instant.now()));
    // the last event reaches the host after the earlier ones; give it a moment
    await()
        .pollDelay(300, TimeUnit.MILLISECONDS)
        .atMost(3, TimeUnit.SECONDS)
        .until(() -> host.held("eng").size() == 1);
  }

  @Test
  void runningSupervisorsAreFoundByAttachmentAndBySupervisor() {
    attach(pausing(10));

    assertThat(host.attached("eng")).isPresent();
    assertThat(host.attached("nope")).isEmpty();
    assertThat(host.attachedOf("p")).extracting(b -> b.attachment().id()).containsExactly("eng");
    assertThat(host.attachedOf("other")).isEmpty();
  }

  @Test
  void feedThatFailsDoesNotStopTheHostFromStarting() {
    final ExecutionEventFeed broken = mock(ExecutionEventFeed.class);
    when(broken.events()).thenReturn(Flux.error(new IllegalStateException("feed down")));
    final SupervisorHost other =
        SupervisorHostFixture.create(
            providerOf(),
            broken,
            dispatcher,
            new InMemoryExecutionLogStore(),
            new SimpleMeterRegistry(),
            false,
            20,
            100);
    try {
      assertThatCode(other::start).doesNotThrowAnyException();
    } finally {
      other.stop();
    }
  }

  @Test
  void stopOfTheRunBySomeoneElseReleasesItToo() {
    host.start();
    attach(
        pausing(10),
        new Directive.Command("k1", new PauseWorkflowCommand("e1"), Cause.event("x"), null, null));
    await().atMost(3, TimeUnit.SECONDS).until(() -> host.held("eng").size() == 1);

    feed.publish(
        new ExecutionEvent.ControlOutcome(
            "e1", "s", "w", "run.stop", "key:alice", true, null, Instant.now(), null, "OPERATOR"));
    await().atMost(3, TimeUnit.SECONDS).until(() -> host.held("eng").isEmpty());
  }
}
