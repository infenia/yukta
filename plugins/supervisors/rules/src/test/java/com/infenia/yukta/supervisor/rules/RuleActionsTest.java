// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.RunStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.expression.EvaluationException;
import reactor.core.publisher.Flux;

/** Rules with several actions, and what a condition may do. */
@NoArgsConstructor
class RuleActionsTest {

  private static final ExecutionEvent FAILED =
      new ExecutionEvent.NodeStatusChanged(
          "e", "s", "w", "n", "m", RunStatus.FAILED, Map.of("code", 500), Instant.EPOCH);

  private static RuleHarness rules(final String then) {
    return new RuleHarness(
        RuleEngine.read(
            "{\"rules\":[{\"id\":\"r\",\"when\":{\"count\":2},\"then\":" + then + "}]}"),
        Clock.systemUTC());
  }

  @Test
  void actionsRunInOrderAndTheEventCountsOnce() {
    final RuleHarness rules = rules("[{\"command\":\"StopNode\"},{\"command\":\"PauseWorkflow\"}]");

    assertThat(rules.supervise(Flux.just(FAILED)).collectList().block()).isEmpty();
    assertThat(rules.supervise(Flux.just(FAILED)).collectList().block())
        .hasExactlyElementsOfTypes(
            ExecutionControlCommand.StopNodeCommand.class,
            ExecutionControlCommand.PauseWorkflowCommand.class);
  }

  @Test
  void noActionAndReservedActionsAreRefused() {
    assertThatThrownBy(() -> rules("[]")).hasMessageContaining("needs both when and then");
    assertThatThrownBy(() -> rules("[{\"notify\":{}}]")).hasMessageContaining("notify");
    assertThatThrownBy(() -> rules("[{\"consult\":{}}]")).hasMessageContaining("consult");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "metadata['code'] == 500",
        "metadata.code + 1 > 500 and not (status == 'SUCCEEDED')",
        "status matches 'FAIL.*' or false",
        "status == 'FAILED' ? true : false"
      })
  void conditionMayRead(final String condition) {
    assertThat(holds(condition)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "status.equals('FAILED')",
        "status.length() > 0",
        "T(java.lang.Runtime) != null",
        "new String('x') == 'x'",
        "@bean == null",
        "(status = 'SUCCEEDED') == 'SUCCEEDED'"
      })
  void conditionMayNotCallCreateOrAssign(final String condition) {
    assertThatThrownBy(() -> holds(condition)).isInstanceOf(EvaluationException.class);
  }

  private static boolean holds(final String condition) {
    return Conditions.holds(Conditions.parse("r", condition), Fields.eventFields(FAILED));
  }
}
