// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.exception.NoMatchingBranchException;
import com.infenia.yukta.plugin.exception.WorkflowExecutionException;
import com.infenia.yukta.plugin.type.ProcessorPlugin;
import com.infenia.yukta.plugin.type.StreamMode;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/** Pins the defaults every plugin inherits, so changing one is a deliberate act. */
class PluginContractDefaultsTest {

  private final ProcessorPlugin plugin =
      new ProcessorPlugin() {
        @Override
        public String getType() {
          return "t";
        }

        @Override
        public Flux<Message<?>> process(final Flux<Message<?>> in, final NodeConfig c) {
          return in;
        }
      };

  @Test
  void defaultsAreStable() {
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of()))).isEqualTo(Duration.ofSeconds(30));
    assertThat(plugin.getMinimumTimeout(NodeConfig.of(Map.of()))).isEqualTo(Duration.ZERO);
    assertThat(plugin.getDefaultBufferSize()).isEqualTo(1024);
    assertThat(plugin.getOutputPorts(NodeConfig.of(Map.of()))).containsExactly("default");
    assertThat(plugin.getOutputPorts(NodeConfig.of(Map.of()))).containsExactly("default");
    assertThat(plugin.isBlocking()).isFalse();
    assertThat(plugin.getTier()).isEqualTo(PluginTier.CORE);
    assertThat(plugin.isRestricted()).isFalse();
    assertThat(PluginTier.values())
        .containsExactly(PluginTier.CORE, PluginTier.EXTENDED, PluginTier.SPECIFIC);
    assertThat(PluginTier.valueOf("SPECIFIC")).isSameAs(PluginTier.SPECIFIC);
    assertThat(plugin.requiresControlPlane(NodeConfig.of(Map.of()))).isFalse();
    assertThat(plugin.requiresControlPlane(NodeConfig.of(Map.of("budget", Map.of())))).isFalse();
    assertThat(plugin.streamMode()).isEqualTo(StreamMode.PER_MESSAGE);
    assertThat(StreamMode.values()).containsExactly(StreamMode.PER_MESSAGE, StreamMode.STREAM);
    assertThat(StreamMode.valueOf("STREAM")).isSameAs(StreamMode.STREAM);
    assertThat(plugin.describe()).isEqualTo(PluginDescriptor.EMPTY);
    assertThat(plugin.getConfigSchema()).isEmpty();
    StepVerifier.create(plugin.onControlSignal(null)).verifyComplete();
    StepVerifier.create(
            plugin.validateInContext(
                new WorkflowContext("n", java.util.List.of(), java.util.List.of()),
                NodeConfig.of(Map.of())))
        .verifyComplete();
  }

  @Test
  void branchFailuresAreWorkflowExecutionExceptions() {
    assertThat(new NoMatchingBranchException("x")).isInstanceOf(WorkflowExecutionException.class);
  }
}
