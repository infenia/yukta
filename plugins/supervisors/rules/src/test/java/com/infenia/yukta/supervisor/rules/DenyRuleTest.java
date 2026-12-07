// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.supervisor.rules.RuleSet.Deny;
import org.junit.jupiter.api.Test;

class DenyRuleTest {

  @Test
  void namesTheCommandByItsOpOrItsOlderJavaName() {
    final DenyRule rule = new DenyRule("r1", new Deny("StopWorkflow", null, null));
    assertThat(rule.matchesName("run.stop")).isTrue();
    assertThat(rule.matchesName("run.pause")).isFalse();
    assertThat(rule.reason()).isEqualTo("denied by rule r1");
  }

  @Test
  void refusesRuleThatNamesNoCommand() {
    assertThatThrownBy(() -> new DenyRule("r2", new Deny(" ", null, null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("must name the command to deny");
  }

  @Test
  void refusesRuleThatNamesUnknownCommand() {
    assertThatThrownBy(() -> new DenyRule("r3", new Deny("Nope", null, null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("names no command: 'Nope'");
  }
}
