// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.AnswerInputCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.EscalateInputCommand;
import com.infenia.yukta.plugin.control.Supervisor;
import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.EngineConfig;
import com.infenia.yukta.plugin.control.engine.EngineContext;
import com.infenia.yukta.plugin.input.InputRisk;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

/**
 * The example profile in {@code examples/1-standalone/08-supervisor-profiles} loads and does what
 * it says.
 */
@NoArgsConstructor
class InputRulesExampleTest {

  private static Supervisor example() throws IOException {
    final Path file =
        Path.of(
            System.getProperty(
                "yukta.example.input-rules",
                // PIT runs the tests in its own JVM without the Gradle property; its working
                // directory is the module's (#2134).
                "../../../examples/1-standalone/08-supervisor-profiles/input-requests.json"));
    return JsonMapper.builder()
        .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
        .build()
        .readValue(Files.readString(file), Supervisor.class);
  }

  @Test
  void exampleProfileApprovesLowRiskStagingAndEscalatesTheRest() throws IOException {
    final Supervisor profile = example();
    final RuleEngine engine =
        new RuleEngineFactory()
            .create(new EngineConfig(profile.settings()), EngineContext.detached("p"));

    final List<ExecutionControlCommand> commands =
        RuleHarness.directives(
                engine,
                Flux.just(
                    InputEvents.requested(InputRisk.LOW, Map.of("environment", "staging")),
                    InputEvents.requested(InputRisk.LOW, Map.of("environment", "production")),
                    InputEvents.requested(InputRisk.HIGH, Map.of("environment", "staging"))))
            .map(Directive.Command::command)
            .collectList()
            .block();

    assertThat(profile.type()).isEqualTo(RuleEngineFactory.TYPE);
    assertThat(engine.warning()).isEmpty();
    assertThat(commands).hasSize(3);
    assertThat(commands.getFirst())
        .isInstanceOfSatisfying(
            AnswerInputCommand.class,
            answer -> {
              assertThat(answer.decision()).isEqualTo("approve");
              assertThat(answer.rationale()).startsWith("rule approve-low-risk-staging: policy 7");
            });
    assertThat(commands.subList(1, 3))
        .allSatisfy(command ->
            assertThat(command)
                .isInstanceOfSatisfying(
                    EscalateInputCommand.class,
                    escalate -> assertThat(escalate.advice()).contains("staging")));
  }
}
