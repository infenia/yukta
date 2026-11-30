// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.supervisor.rules.RuleSet.Then;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RuleCommandsTest {

  private static final String RUN = "run";

  private static Then then(final String command) {
    return new Then(command, null, null, null, null, null, null, null, null, null);
  }

  @Test
  void runCommandByOpBecomesItsWorkflowCommand() {
    assertThat(RuleCommands.commandFor(then("run.pause"), RUN, "n", "new", Map.of()))
        .isEqualTo(new ExecutionControlCommand.PauseWorkflowCommand(RUN));
  }

  @Test
  void unknownRunCommandIsRefused() {
    assertThatThrownBy(() -> RuleCommands.commandFor(then("run.bogus"), RUN, "n", "new", Map.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Unknown command in rule: 'run.bogus'");
  }

  @Test
  void blankCommandIsRefusedAsUnknown() {
    assertThatThrownBy(() -> RuleCommands.commandFor(then(""), RUN, "n", "new", Map.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Unknown command in rule: ''");
  }
}
