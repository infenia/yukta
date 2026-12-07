// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.SupervisorCategory;
import com.infenia.yukta.plugin.control.TaskStatus;
import com.infenia.yukta.plugin.control.engine.Cursor;
import com.infenia.yukta.plugin.control.engine.EngineConfig;
import com.infenia.yukta.plugin.control.engine.EngineContext;
import com.infenia.yukta.plugin.control.engine.EngineDescriptor;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import reactor.core.publisher.Flux;

/** Tests for the behaviour described by {@link RuleEngineFactory}. */
@NoArgsConstructor
@SuppressWarnings("PMD.AvoidDuplicateLiterals")
class RuleEngineFactoryTest {

  private final RuleEngineFactory factory = new RuleEngineFactory();

  private static final ExecutionEvent FAILURE =
      new ExecutionEvent.NodeStatusChanged(
          "e", "s", "w", "n", "echo", TaskStatus.FAILURE, null, Instant.EPOCH);

  private RuleEngine create(final Map<String, Object> settings) {
    return factory.create(new EngineConfig(settings), EngineContext.detached("p"));
  }

  @Test
  void makesRuleSupervisorFromTheRulesInTheSettings() {
    final Map<String, Object> settings =
        Map.of(
            "rules",
            List.of(
                Map.of(
                    "id", "pause",
                    "when", Map.of("event", "NodeStatusChanged", "status", "FAILURE"),
                    "then", Map.of("command", "PauseWorkflow"))));

    final RuleEngine engine = create(settings);

    assertThat(factory.type()).isEqualTo("rules");
    assertThat(RuleHarness.directives(engine, Flux.just(FAILURE)).collectList().block()).hasSize(1);
    assertThat(factory.presets()).isNotEmpty();
  }

  @Test
  void capabilitySettingsSitNextToTheRulesAndSilenceTheAnswerWarning() {
    final List<Object> rules =
        List.of(
            Map.of(
                "id", "approve",
                "when", Map.of("event", "InputRequested"),
                "then", Map.of("answer", Map.of("decision", "approve"))));

    final RuleEngine allowed =
        create(Map.of("rules", rules, "canAnswer", true, "maxRisk", "MEDIUM"));
    final RuleEngine notAllowed =
        create(Map.of("rules", rules, "allowedCommands", List.of("EscalateInputCommand")));

    assertThat(allowed.warning()).isEmpty();
    assertThat(notAllowed.warning()).isPresent();
  }

  @Test
  void describesItselfAndDeclaresTheRuleSettings() {
    final EngineDescriptor described = factory.describe();

    assertThat(described.name()).isEqualTo("Rules");
    assertThat(described.category()).isEqualTo(SupervisorCategory.RULES);
    assertThat(described.canInitiate()).isTrue();
    assertThat(described.drivers())
        .contains(
            com.infenia.yukta.plugin.control.engine.Signal.Kind.TICK,
            com.infenia.yukta.plugin.control.engine.Signal.Kind.REVIEW);
    assertThat(described.uiDesign()).isPresent();
    assertThat(described.exampleSettings()).containsKey("rules");
    assertThat(factory.getConfigSchema()).isEqualTo(RuleEngine.SCHEMA);
  }

  @Test
  void invalidRuleOrMisspelledFieldIsRefused() {
    final EngineConfig misspelled = new EngineConfig(Map.of("rulez", List.of()));
    final EngineConfig noId =
        new EngineConfig(Map.of("rules", List.of(Map.of("when", Map.of("status", "FAILURE")))));

    assertThatThrownBy(() -> factory.validate(misspelled))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> factory.validate(noId)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void ruleRecordsAreBindableInNativeImage() {
    final RegisterReflectionForBinding hint =
        RuleEngineFactory.class.getAnnotation(RegisterReflectionForBinding.class);
    final RuntimeHints hints = new RuntimeHints();

    new BindingReflectionHintsRegistrar().registerReflectionHints(hints.reflection(), hint.value());

    // the top record and a nested one: Jackson reads their components in the native binary
    for (final Class<?> type : List.of(RuleSet.class, RuleSet.Deny.class, RuleSet.When.class)) {
      assertThat(
              RuntimeHintsPredicates.reflection()
                  .onType(type)
                  .withMemberCategory(MemberCategory.INVOKE_DECLARED_CONSTRUCTORS))
          .accepts(hints);
    }
  }

  @Test
  void validateRefusesBadRulesAndTheEngineIgnoresOtherSignals() {
    factory.validate(new EngineConfig(Map.of("rules", List.of())));
    assertThatThrownBy(
            () -> factory.validate(new EngineConfig(Map.of("rules", List.of(Map.of("id", "x"))))))
        .isInstanceOf(IllegalArgumentException.class);
    final var started =
        new com.infenia.yukta.plugin.control.engine.Signal.Started(
            "first", new Cursor("e0"), List.of(), List.of(), List.of());
    assertThat(create(Map.of("rules", List.of())).run(Flux.just(started)).collectList().block())
        .isEmpty();
  }
}
