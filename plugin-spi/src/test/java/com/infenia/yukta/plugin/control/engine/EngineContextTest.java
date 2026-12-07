// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.plugin.control.SupervisorPreset;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/** What an engine reaches: its context, its reads and the presets of its type. */
class EngineContextTest {

  /** A factory that keeps the context it was given, so the test can use it. */
  @Test
  void nothingIsReadBeforeTheSupervisorIsAttached() {
    StepVerifier.create(EngineReads.NONE.executions(null, 5)).verifyComplete();
    StepVerifier.create(EngineReads.NONE.openInputs(5)).verifyComplete();
    final EngineContext bare =
        new EngineContext() {
          @Override
          public String self() {
            return "s";
          }

          @Override
          public Flux<Instant> ticks(final Duration period) {
            return Flux.empty();
          }

          @Override
          public Map<String, Object> state() {
            return Map.of();
          }
        };
    assertThat(bare.reads()).isSameAs(EngineReads.NONE);
    assertThat(new EngineReads.RunView("s", "e", "w", "RUNNING", null).executionId())
        .isEqualTo("e");
  }

  @Test
  void presetKeepsCopyAndNeedsNameAndDescription() {
    final Map<String, Object> settings =
        new java.util.concurrent.ConcurrentHashMap<>(Map.of("a", 1));
    final SupervisorPreset preset = new SupervisorPreset("p", "d", settings);
    settings.put("b", 2);
    assertThat(preset.settings()).containsOnlyKeys("a");
    assertThatThrownBy(() -> preset.settings().put("c", 3))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> new SupervisorPreset(null, "d", Map.of()))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new SupervisorPreset("p", null, Map.of()))
        .isInstanceOf(NullPointerException.class);
  }
}
