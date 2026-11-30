// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** The node configuration a plugin gets: a read-only map with typed reads. */
@NoArgsConstructor
// a HashMap holds the null value a ConcurrentHashMap refuses; keys repeat across cases on purpose
@SuppressWarnings({"PMD.UseConcurrentHashMap", "PMD.AvoidDuplicateLiterals"})
class NodeConfigTest {

  @Test
  void readOnlyCopyKeepsNulls() {
    final Map<String, Object> source = new HashMap<>();
    source.put("a", 1);
    source.put("gone", null);
    final NodeConfig config = NodeConfig.of(source);
    source.put("later", 2);

    assertThat(config).containsEntry("a", 1).containsKey("gone").doesNotContainKey("later");
    assertThat(config.get("a")).isEqualTo(1);
    assertThat(config.containsKey("gone")).isTrue();
    assertThat(config).hasSize(2).isNotEqualTo(Map.of());
    assertThatThrownBy(() -> config.put("b", 2)).isInstanceOf(UnsupportedOperationException.class);
    assertThat(NodeConfig.of(config)).isSameAs(config);
    assertThat(NodeConfig.of(null)).isSameAs(NodeConfig.EMPTY);
    assertThat(NodeConfig.of(Map.of())).isSameAs(NodeConfig.EMPTY);
  }

  @Test
  void typedReads() {
    final NodeConfig config =
        NodeConfig.of(
            Map.of(
                "name",
                "x",
                "count",
                3,
                "on",
                true,
                "text",
                "2.5",
                "bad",
                "nope",
                "list",
                List.of(1),
                "nested",
                Map.of("k", "v")));

    assertThat(config.text("name")).hasValue("x");
    assertThat(config.text("count")).hasValue("3");
    assertThat(config.text("on")).hasValue("true");
    assertThat(config.text("list")).isEmpty();
    assertThat(config.number("count")).hasValue(3.0);
    assertThat(config.number("text")).hasValue(2.5);
    assertThat(config.number("bad")).isEmpty();
    assertThat(config.number("list")).isEmpty();
    assertThat(config.flag("on", false)).isTrue();
    assertThat(config.flag("name", true)).isFalse();
    assertThat(config.flag("missing", true)).isTrue();
    assertThat(config.list("list")).isEqualTo(List.of(1));
    assertThat(config.list("name")).isEmpty();
    assertThat(config.section("nested").get("k")).isEqualTo("v");
    assertThat(config.section("name")).isSameAs(NodeConfig.EMPTY);
  }

  @Test
  void durations() {
    final NodeConfig config =
        NodeConfig.of(
            Map.of(
                "ms", "500ms",
                "s", "30s",
                "m", "5m",
                "h", "2h",
                "plain", "7",
                "number", 1.5,
                "bad", "soon",
                "list", List.of()));

    assertThat(config.duration("ms")).hasValue(Duration.ofMillis(500));
    assertThat(config.duration("s")).hasValue(Duration.ofSeconds(30));
    assertThat(config.duration("m")).hasValue(Duration.ofMinutes(5));
    assertThat(config.duration("h")).hasValue(Duration.ofHours(2));
    assertThat(config.duration("plain")).hasValue(Duration.ofSeconds(7));
    assertThat(config.duration("number")).hasValue(Duration.ofMillis(1500));
    assertThat(config.duration("bad")).isEmpty();
    assertThat(config.duration("list")).isEmpty();
    assertThat(config.duration("missing")).isEmpty();
  }
}
