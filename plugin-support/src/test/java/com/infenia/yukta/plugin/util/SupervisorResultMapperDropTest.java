// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.util;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.StopMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

@SuppressWarnings({"PMD.AvoidDuplicateLiterals", "PMD.UseConcurrentHashMap"})
class SupervisorResultMapperDropTest {

  private static Map<String, Object> entry(final String type, final Object... pairs) {
    final Map<String, Object> m = new HashMap<>();
    m.put("type", type);
    for (int i = 0; i + 1 < pairs.length; i += 2) {
      m.put((String) pairs[i], pairs[i + 1]);
    }
    return m;
  }

  private static List<Object> results(final Object... entries) {
    return List.of(Map.of("commands", List.of(entries)));
  }

  private static SupervisorResultMapper.Mapped map(final Set<String> allowed, final Object... e) {
    return SupervisorResultMapper.map(results(e), allowed, "run", 10);
  }

  @Test
  void unknownMalformedAndOverTheCapAreDroppedAndCounted() {
    final List<Object> many = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      many.add(entry("PauseWorkflow"));
    }
    many.add("not a map");
    many.add(Map.of("no", "type"));
    many.add(entry("Nonsense"));
    many.add(entry("PauseNode"));
    many.add(entry("SetPriority", "priority", "high"));
    many.add(entry("StopWorkflow", "mode", "NOPE"));
    final var mapped =
        SupervisorResultMapper.map(
            List.of(Map.of("commands", many)), Set.of("StopWorkflowCommand"), "run", 2);
    assertThat(mapped.commands()).hasSize(2);
    assertThat(mapped.dropped()).isEqualTo(8);
  }

  @Test
  void entriesThatAreNotCommandsAreDroppedBeforeTheCap() {
    final var mapped =
        map(
            Set.of("NonsenseCommand"),
            "not a map",
            Map.of("no", "type"),
            entry("Nonsense"),
            entry("PauseNode", "nodeId", " "),
            entry("PauseNode", "nodeId", 5),
            entry("SetPriority"),
            entry("PauseWorkflow"));
    assertThat(mapped.commands()).hasSize(1);
    assertThat(mapped.dropped()).isEqualTo(6);
  }

  @Test
  void entryNamedByOpIsReadAsItsOpAndGrantsOnlyCountCommands() {
    final var byOp = map(Set.of(), Map.of("op", "run.pause"));
    assertThat(byOp.commands())
        .containsExactly(new ExecutionControlCommand.PauseWorkflowCommand("run"));
    assertThat(byOp.dropped()).isZero();

    final var ungranted = map(Set.of("StartWorkflowCommand"), entry("StartWorkflow"));
    assertThat(ungranted.commands()).isEmpty();
    assertThat(ungranted.dropped()).isEqualTo(1);

    final var mapped =
        map(Set.of("Bogus", "StopWorkflowCommand"), entry("StopWorkflow", "mode", "CANCEL"));
    assertThat(mapped.commands())
        .containsExactly(
            new ExecutionControlCommand.StopWorkflowCommand("run", null, StopMode.CANCEL));
  }

  @Test
  void opKeyWinsOverTypeAndNonTextNamesAreDropped() {
    final var mapped =
        map(
            Set.of(),
            Map.of("op", "run.pause", "type", "Nonsense"),
            Map.of("type", 5),
            Map.of("op", 5));
    assertThat(mapped.commands())
        .containsExactly(new ExecutionControlCommand.PauseWorkflowCommand("run"));
    assertThat(mapped.dropped()).isEqualTo(2);
  }

  @Test
  void grantedNamesThatAreNoCommandGrantNothing() {
    final var mapped = map(Set.of("NonsenseCommand"), entry("StopWorkflow", "reason", "x"));
    assertThat(mapped.commands()).isEmpty();
    assertThat(mapped.dropped()).isEqualTo(1);
  }

  @Test
  void knownOpWithNoMappingIsDroppedEvenWhenGranted() {
    final var mapped = map(Set.of("run.start"), entry("StartWorkflow"));
    assertThat(mapped.commands()).isEmpty();
    assertThat(mapped.dropped()).isEqualTo(1);
  }

  @Test
  void resultWithoutCommandsGivesNothing() {
    assertThat(SupervisorResultMapper.map(List.of(), Set.of(), "run", 10).commands()).isEmpty();
    assertThat(
            SupervisorResultMapper.map(List.of("x", Map.of("a", 1)), Set.of(), "run", 10).dropped())
        .isZero();
    assertThat(
            SupervisorResultMapper.map(List.of(Map.of("commands", "no")), Set.of(), "run", 10)
                .commands())
        .isEmpty();
  }
}
