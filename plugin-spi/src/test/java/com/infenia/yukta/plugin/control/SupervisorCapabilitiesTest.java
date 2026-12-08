// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.plugin.input.InputRisk;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

@SuppressWarnings({"PMD.AvoidDuplicateLiterals", "PMD.TooManyMethods"})
class SupervisorCapabilitiesTest {

  private static Supervisor profile(final Map<String, Object> settings) {
    return new Supervisor("p", "rules", settings, false);
  }

  @Test
  void starGrantsEveryCommandInEachList() {
    final List<String> all = List.of("*");
    final SupervisorCapabilities caps =
        SupervisorCapabilities.from(
            profile(Map.of("allowedCommands", all, "initiative", all, "operatorAccess", all)),
            Set.of());
    final ExecutionControlCommand pause = new ExecutionControlCommand.PauseWorkflowCommand("e");

    assertThat(caps.allows(pause)).isTrue();
    assertThat(caps.mayInitiate(pause)).isTrue();
    assertThat(caps.allowsOperator(pause)).isTrue();
  }

  @Test
  void withNoSettingsEverythingOldIsAllowedAndNothingNewIs() {
    final SupervisorCapabilities caps = SupervisorCapabilities.from(profile(Map.of()));
    assertThat(caps.allowedCommands()).containsExactly("*");
    assertThat(caps.canAnswer()).isFalse();
    assertThat(caps.maxRisk()).isEqualTo(InputRisk.LOW);
    assertThat(caps.allows(new ExecutionControlCommand.StopWorkflowCommand("e", "r"))).isTrue();
    assertThat(caps.mayAnswer(InputRisk.LOW)).isFalse();
  }

  @Test
  void theFactoryDefaultAppliesWhenTheProfileDoesNotSay() {
    final SupervisorCapabilities none = SupervisorCapabilities.from(profile(Map.of()), Set.of());
    assertThat(none.allows(new ExecutionControlCommand.PauseWorkflowCommand("e"))).isFalse();
    final SupervisorCapabilities profileWins =
        SupervisorCapabilities.from(
            profile(Map.of("allowedCommands", List.of("PauseWorkflowCommand"))), Set.of());
    assertThat(profileWins.allows(new ExecutionControlCommand.PauseWorkflowCommand("e"))).isTrue();
  }

  @Test
  void readsEverySetting() {
    final SupervisorCapabilities caps =
        SupervisorCapabilities.from(
            profile(
                Map.of(
                    "allowedCommands",
                    List.of("PauseWorkflowCommand", "AnswerInputCommand"),
                    "canAnswer",
                    true,
                    "maxRisk",
                    "medium")));
    assertThat(caps.allowedCommands()).containsExactlyInAnyOrder("run.pause", "input.answer");
    assertThat(caps.allows(new ExecutionControlCommand.PauseWorkflowCommand("e"))).isTrue();
    assertThat(caps.allows(new ExecutionControlCommand.StopWorkflowCommand("e", "r"))).isFalse();
    assertThat(caps.mayAnswer(InputRisk.LOW)).isTrue();
    assertThat(caps.mayAnswer(InputRisk.MEDIUM)).isTrue();
    assertThat(caps.mayAnswer(InputRisk.HIGH)).isFalse();
  }

  @Test
  void flagMayBeTheStringTrueOrFalse() {
    assertThat(SupervisorCapabilities.from(profile(Map.of("canAnswer", "TRUE"))).canAnswer())
        .isTrue();
    assertThat(SupervisorCapabilities.from(profile(Map.of("canAnswer", "false"))).canAnswer())
        .isFalse();
    assertThatThrownBy(() -> SupervisorCapabilities.from(profile(Map.of("canAnswer", "yes"))))
        .hasMessage("canAnswer must be true or false");
    assertThatThrownBy(() -> SupervisorCapabilities.from(profile(Map.of("canAnswer", 1))))
        .hasMessage("canAnswer must be true or false");
  }

  @Test
  void badSettingsAreRefusedWithClearMessage() {
    assertThatThrownBy(() -> SupervisorCapabilities.from(profile(Map.of("maxRisk", "huge"))))
        .hasMessage("maxRisk must be LOW, MEDIUM or HIGH, not 'huge'");
    assertThatThrownBy(() -> SupervisorCapabilities.from(profile(Map.of("maxRisk", 3))))
        .hasMessage("maxRisk must be LOW, MEDIUM or HIGH");
    assertThatThrownBy(
            () -> SupervisorCapabilities.from(profile(Map.of("allowedCommands", "Pause"))))
        .hasMessage("allowedCommands must be a list of command names");
    assertThatThrownBy(() ->
            SupervisorCapabilities.from(
                profile(Map.of("allowedCommands", List.of("NukeEverythingCommand")))))
        .hasMessageContaining("Unknown command in allowedCommands: 'NukeEverythingCommand'")
        .hasMessageContaining("input.answer");
    assertThatThrownBy(
            () -> SupervisorCapabilities.from(profile(Map.of("allowedCommands", List.of(7)))))
        .hasMessageContaining("Unknown command in allowedCommands: '7'");
  }

  @Test
  void theCommandNamesCoverEveryPermittedCommand() {
    final SupervisorCapabilities caps =
        SupervisorCapabilities.from(
            profile(
                Map.of(
                    "allowedCommands",
                    java.util.Arrays.stream(ExecutionControlCommand.class.getPermittedSubclasses())
                        .map(Class::getSimpleName)
                        .toList())));
    assertThat(caps.allowedCommands()).hasSize(23);
  }

  @Test
  void everyPermittedCommandHasAnOp_andTheListedNamesAreTheOps() {
    assertThat(ExecutionControlCommand.OPS.keySet().stream().map(Class::getName).toList())
        .containsExactlyInAnyOrderElementsOf(
            java.util.Arrays.stream(ExecutionControlCommand.class.getPermittedSubclasses())
                .map(Class::getName)
                .toList());
    assertThat(SupervisorCapabilities.commandNames())
        .containsExactlyInAnyOrderElementsOf(ExecutionControlCommand.OPS.values());
    assertThat(SupervisorCapabilities.commandNames()).doesNotHaveDuplicates();
  }

  @Test
  void olderJavaNamesAreReadAsTheirOps() {
    final SupervisorCapabilities caps =
        SupervisorCapabilities.from(
            profile(
                Map.of(
                    "allowedCommands",
                    List.of("PauseWorkflowCommand", "StopWorkflow", "node.skip"),
                    "operatorAccess",
                    List.of("RestartCommand"))));
    assertThat(caps.allowedCommands())
        .containsExactlyInAnyOrder("run.pause", "run.stop", "node.skip");
    assertThat(caps.allows(new ExecutionControlCommand.PauseWorkflowCommand("e"))).isTrue();
    assertThat(caps.allowsOperator(new ExecutionControlCommand.RestartCommand("e", "n"))).isTrue();
    assertThat(ExecutionControlCommand.opOf("Nope")).isNull();
  }

  @Test
  void operatorAccessIsNoneUnlessCommandsAreListed() {
    final SupervisorCapabilities none = SupervisorCapabilities.from(profile(Map.of()));
    final SupervisorCapabilities listed =
        SupervisorCapabilities.from(
            profile(Map.of("operatorAccess", List.of("PauseWorkflowCommand"))));
    final ExecutionControlCommand pause = new ExecutionControlCommand.PauseWorkflowCommand("e");
    final ExecutionControlCommand resume = new ExecutionControlCommand.ResumeWorkflowCommand("e");

    assertThat(none.operatorAccess()).isEmpty();
    assertThat(none.allowsOperator(pause)).isFalse();
    assertThat(listed.allowsOperator(pause)).isTrue();
    assertThat(listed.allowsOperator(resume)).isFalse();
    assertThat(
            new SupervisorCapabilities(SupervisorCapabilities.ALL_COMMANDS, false, InputRisk.LOW)
                .operatorAccess())
        .isEmpty();
    assertThat(
            new SupervisorCapabilities(
                    SupervisorCapabilities.ALL_COMMANDS, false, InputRisk.LOW, null)
                .operatorAccess())
        .isEmpty();
  }

  @Test
  void initiativeIsNoneUnlessCommandsAreListedAndTheLimitHasDefault() {
    final SupervisorCapabilities none = SupervisorCapabilities.from(profile(Map.of()));
    final SupervisorCapabilities listed =
        SupervisorCapabilities.from(
            profile(
                Map.of(
                    "initiative", List.of("PauseWorkflowCommand"), "maxInitiativePerMinute", 3)));
    final ExecutionControlCommand pause = new ExecutionControlCommand.PauseWorkflowCommand("e");

    assertThat(none.initiative()).isEmpty();
    assertThat(none.mayInitiate(pause)).isFalse();
    assertThat(none.maxInitiativePerMinute())
        .isEqualTo(SupervisorContract.DEFAULT_INITIATIVE_PER_MINUTE);
    assertThat(listed.mayInitiate(pause)).isTrue();
    assertThat(listed.maxInitiativePerMinute()).isEqualTo(3);
    assertThatThrownBy(
            () -> SupervisorCapabilities.from(profile(Map.of("maxInitiativePerMinute", 0))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> SupervisorCapabilities.from(profile(Map.of("maxInitiativePerMinute", "ten"))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new SupervisorCapabilities(
                SupervisorCapabilities.ALL_COMMANDS, false, InputRisk.LOW, null, null, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(
            new SupervisorCapabilities(
                    SupervisorCapabilities.ALL_COMMANDS, false, InputRisk.LOW, null, null, 1)
                .initiative())
        .isEmpty();
  }

  @Test
  void channelsAreNamed() {
    assertThat(ControlActor.CHANNEL_KEY).isEqualTo("yukta.control.channel");
    assertThat(ControlActor.Channel.values())
        .extracting(Enum::name)
        .containsExactly("OPERATOR", "ENGINE", "SYSTEM");
  }

  @Test
  void actorKindsAreNamed() {
    assertThat(ControlActor.KIND_KEY).isEqualTo("yukta.control.actor.kind");
    assertThat(Principal.Kind.values())
        .containsExactly(
            Principal.Kind.SUPERVISOR,
            Principal.Kind.HUMAN,
            Principal.Kind.EXTERNAL,
            Principal.Kind.SYSTEM);
  }

  @Test
  void onReviewTimeoutAllowsOnlyWhenSaidSo() {
    assertThat(SupervisorCapabilities.allowsOnReviewTimeout(Map.of())).isFalse();
    assertThat(SupervisorCapabilities.allowsOnReviewTimeout(Map.of("onReviewTimeout", "DENY")))
        .isFalse();
    assertThat(SupervisorCapabilities.allowsOnReviewTimeout(Map.of("onReviewTimeout", "ALLOW")))
        .isTrue();
    assertThatThrownBy(
            () -> SupervisorCapabilities.allowsOnReviewTimeout(Map.of("onReviewTimeout", "maybe")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("onReviewTimeout must be ALLOW or DENY; was 'maybe'");
  }
}
