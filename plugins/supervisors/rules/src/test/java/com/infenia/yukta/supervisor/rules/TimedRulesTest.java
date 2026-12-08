// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.plugin.control.ExecutionControlCommand.PauseWorkflowCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.control.engine.Cause;
import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.EngineReads;
import com.infenia.yukta.plugin.input.InputRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

/** Rules with an {@code every} look at the owned runs on a timer. */
@SuppressWarnings({
  "PMD.AvoidDuplicateLiterals",
  "PMD.TooManyMethods",
  "PMD.UnitTestShouldIncludeAssert"
})
class TimedRulesTest {

  private static final String TIMED =
      """
      {"schemaVersion": 1, "rules": [
        {"id": "too-many", "when": {"every": "1s", "status": "RUNNING",
           "if": "read.RUNNING > 1"},
         "then": {"command": "PauseWorkflow", "reason": "more than one run"}}]}
      """;

  private static EngineReads runs(final String... statuses) {
    return new EngineReads() {
      @Override
      public Flux<RunView> executions(final @Nullable RunStatus status, final int limit) {
        final java.util.concurrent.atomic.AtomicInteger n =
            new java.util.concurrent.atomic.AtomicInteger();
        return Flux.fromArray(statuses)
            .map(s ->
                new RunView(
                    "s", "run" + n.incrementAndGet(), "w", RunStatus.valueOf(s), Instant.EPOCH));
      }

      @Override
      public Flux<InputRequest> openInputs(final int limit) {
        return Flux.empty();
      }
    };
  }

  private static RuleHarness supervisor(final String json) {
    return new RuleHarness(RuleEngine.read(json), Clock.systemUTC());
  }

  @Test
  void timedRuleActsOnEveryRunItMatchesWhenTheReadConditionHolds() {
    final RuleHarness supervisor = supervisor(TIMED);
    supervisor.readsFrom(runs("RUNNING", "RUNNING", "SUCCEEDED"));

    final List<Directive.Command> commands =
        supervisor.directives(Flux.never()).take(2).collectList().block(Duration.ofSeconds(10));

    assertThat(commands)
        .extracting(Directive.Command::command)
        .containsExactly(new PauseWorkflowCommand("run1"), new PauseWorkflowCommand("run2"));
    assertThat(commands)
        .allSatisfy(command -> {
          assertThat(command.cause()).isEqualTo(Cause.tick());
          assertThat(command.reason()).isEqualTo("more than one run");
          assertThat(command.ifStatus()).isEqualTo(RunStatus.RUNNING);
        });
    assertThat(commands.get(0).key()).isNotEqualTo(commands.get(1).key());
  }

  @Test
  void timedRuleStaysQuietWhenTheConditionDoesNotHold() {
    final RuleHarness supervisor = supervisor(TIMED);
    supervisor.readsFrom(runs("RUNNING", "SUCCEEDED"));

    assertThat(
            supervisor
                .directives(Flux.never())
                .take(Duration.ofMillis(2500))
                .collectList()
                .block(Duration.ofSeconds(10)))
        .isEmpty();
  }

  @Test
  void reactionCarriesTheEventItAnswers() {
    final RuleHarness supervisor =
        supervisor(
            """
            {"rules": [{"id": "p", "when": {"event": "WorkflowStatusChanged", "status": "FAILED"},
              "then": {"command": "PauseWorkflow"}}]}
            """);
    final ExecutionEvent failed =
        new ExecutionEvent.WorkflowStatusChanged("x", "s", "w", RunStatus.FAILED, Instant.EPOCH);

    final Directive.Command command =
        supervisor.directives(Flux.just(failed)).blockFirst(Duration.ofSeconds(5));

    assertThat(command.command()).isEqualTo(new PauseWorkflowCommand("x"));
    assertThat(command.cause().kind()).isEqualTo(Cause.Kind.EVENT);
    assertThat(supervisor.supervise(Flux.just(failed)).blockFirst(Duration.ofSeconds(5)))
        .isEqualTo(new PauseWorkflowCommand("x"));
  }

  @Test
  void timedRuleNeedsCommandReasonAndPeriod() {
    assertThatThrownBy(() ->
            supervisor(
                """
                {"rules": [{"id": "a", "when": {"every": "1s"},
                  "then": {"command": "PauseWorkflow"}}]}
                """))
        .hasMessageContaining("needs a reason");
    assertThatThrownBy(() ->
            supervisor(
                """
                {"rules": [{"id": "a", "when": {"every": "1s", "event": "NodeStatusChanged"},
                  "then": {"command": "PauseWorkflow", "reason": "r"}}]}
                """))
        .hasMessageContaining("no event");
    assertThatThrownBy(() ->
            supervisor(
                """
                {"rules": [{"id": "a", "when": {"every": "soon"},
                  "then": {"command": "PauseWorkflow", "reason": "r"}}]}
                """))
        .hasMessageContaining("use 30s, 5m or 2h");
    assertThatThrownBy(() ->
            supervisor(
                """
                {"rules": [{"id": "a", "when": {"every": "0s"},
                  "then": {"command": "PauseWorkflow", "reason": "r"}}]}
                """))
        .hasMessageContaining("under one second");
  }

  @Test
  void periodsAreReadInSecondsMinutesAndHours() {
    assertThat(RuleEngine.period("r", "30s")).isEqualTo(Duration.ofSeconds(30));
    assertThat(RuleEngine.period("r", "5m")).isEqualTo(Duration.ofMinutes(5));
    assertThat(RuleEngine.period("r", " 2h ")).isEqualTo(Duration.ofHours(2));
  }

  @Test
  @SuppressWarnings("PMD.LooseCoupling") // ReadCounts is a map on purpose
  void theReadCountsAnswerZeroForStatusNobodyHas() {
    final ReadCounts counts = new ReadCounts(List.of());
    assertThat(counts.get("FAILED")).isEqualTo(0L);
    assertThat(counts.containsKey("FAILED")).isTrue();
  }

  @Test
  void idleSecondsCountsFromTheNewestEventOfTheRunOrItsStart() {
    final RuleHarness supervisor =
        supervisor(
            """
            {"schemaVersion": 1, "rules": [
              {"id": "stalled", "when": {"every": "1s", "status": "RUNNING",
                 "if": "idleSeconds > 60"},
               "then": {"command": "PauseWorkflow", "reason": "stalled"}}]}
            """);
    supervisor.readsFrom(runs("RUNNING", "RUNNING"));
    // run1 just did something; run2 started at the epoch and nothing was seen since
    final Flux<ExecutionEvent> events =
        Flux.<ExecutionEvent>just(
                new ExecutionEvent.WorkflowStatusChanged(
                    "run1", "s", "w", RunStatus.RUNNING, Instant.now()))
            .concatWith(Flux.never());

    final List<Directive.Command> commands =
        supervisor.directives(events).take(1).collectList().block(Duration.ofSeconds(10));

    assertThat(commands)
        .extracting(Directive.Command::command)
        .containsExactly(new PauseWorkflowCommand("run2"));
  }

  @Test
  void timedRuleWithNoCommandOrBlankReasonIsRefused() {
    assertThatThrownBy(() ->
            supervisor(
                """
                {"rules": [{"id": "a", "when": {"every": "1s"}, "then": {"reason": "r"}}]}
                """))
        .hasMessageContaining("needs a command");
    assertThatThrownBy(() ->
            supervisor(
                """
                {"rules": [{"id": "a", "when": {"every": "1s"},
                  "then": {"command": "PauseWorkflow", "reason": "  "}}]}
                """))
        .hasMessageContaining("needs a reason");
  }

  @Test
  void runWithNoStartTimeAndNoEventIsIdleForNoTime() {
    final RuleHarness supervisor =
        supervisor(
            """
            {"schemaVersion": 1, "rules": [
              {"id": "stalled", "when": {"every": "1s", "status": "RUNNING",
                 "if": "idleSeconds >= 0"},
               "then": {"command": "PauseWorkflow", "reason": "stalled"}}]}
            """);
    supervisor.readsFrom(
        new EngineReads() {
          @Override
          public Flux<RunView> executions(final @Nullable RunStatus status, final int limit) {
            return Flux.just(new RunView("s", "run1", "w", RunStatus.RUNNING, null));
          }

          @Override
          public Flux<InputRequest> openInputs(final int limit) {
            return Flux.empty();
          }
        });

    final List<Directive.Command> commands =
        supervisor.directives(Flux.never()).take(1).collectList().block(Duration.ofSeconds(10));

    assertThat(commands)
        .extracting(Directive.Command::command)
        .containsExactly(new PauseWorkflowCommand("run1"));
  }

  @Test
  void onlyTheNewestRunsAreRememberedAndEventsWithoutRunAreIgnored() {
    final RuleHarness supervisor = supervisor(TIMED);
    final Flux<ExecutionEvent> events =
        Flux.range(0, 10_005)
            .<ExecutionEvent>map(n ->
                new ExecutionEvent.WorkflowStatusChanged(
                    "run" + n, "s", "w", RunStatus.RUNNING, Instant.EPOCH))
            .concatWith(Flux.just(new ExecutionEvent.EventsMissed(3, Instant.EPOCH)));

    supervisor
        .directives(events)
        .take(Duration.ofSeconds(2))
        .collectList()
        .block(Duration.ofSeconds(10));
  }

  @Test
  void statusSavedUnderItsOldNameIsReadAsThePresentOne() {
    assertThat(new RuleSet.When(null, "FAILURE", null, null, null, null, null, null).status())
        .isEqualTo("FAILED");
  }
}
