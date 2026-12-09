// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.testing;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.core.NodeConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

/** {@link StubPlugins}: what each stub emits. */
class StubPluginsTest {

  private static final Map<String, Object> CONFIG =
      Map.of(
          "emit",
          List.of(Map.of("payload", "a", "port", "success"), Map.of("payload", "b"), "junk"));

  private final StubPlugins plugins = new StubPlugins();

  @Test
  void triggerEmitsTheStubbedMessagesWithTheirPorts() {
    final List<Message<?>> out =
        plugins.stubTrigger().start(NodeConfig.of(CONFIG)).collectList().block();

    assertThat(out).extracting(m -> (Object) m.payload()).containsExactly("a", "b");
    assertThat(out).extracting(Message::sourcePort).containsExactly("success", null);
    assertThat(plugins.stubTrigger().start(NodeConfig.of(Map.of())).collectList().block())
        .isEmpty();
    assertThat(
            plugins.stubTrigger().start(NodeConfig.of(Map.of("emit", "x"))).collectList().block())
        .isEmpty();
  }

  @Test
  void processorEmitsTheStubForEveryInput_andDeclaresTheCommonPorts() {
    final Flux<Message<?>> input =
        Flux.just(
            DefaultMessage.create(UUID.randomUUID(), "1"),
            DefaultMessage.create(UUID.randomUUID(), "2"));

    assertThat(plugins.stubProcessor().process(input, NodeConfig.of(CONFIG)).collectList().block())
        .hasSize(4);
    assertThat(plugins.stubProcessor().getOutputPorts(NodeConfig.of(CONFIG)))
        .containsExactly("default", "success", "failure");
    assertThat(plugins.stubProcessor().getType()).isEqualTo(StubPlugins.PROCESSOR);
  }

  @Test
  void terminalTakesEverythingAndEmitsNothing() {
    final Flux<Message<?>> input = Flux.just(DefaultMessage.create(UUID.randomUUID(), "1"));

    plugins.stubTerminal().consume(input, NodeConfig.of(Map.of())).block();

    assertThat(plugins.stubTerminal().getType()).isEqualTo(StubPlugins.TERMINAL);
    assertThat(plugins.stubTrigger().getType()).isEqualTo(StubPlugins.TRIGGER);
  }

  @Test
  void specAndReportCopyTheirCollections() {
    final List<String> reached = new ArrayList<>(List.of("a"));
    final var expect = new WorkflowTestSpec.Expect(null, reached, null, null);
    final var spec = new WorkflowTestSpec(Map.of("k", "v"), Map.of(), expect, List.of(), 1);
    reached.add("b");

    assertThat(spec.expect().reached()).containsExactly("a");
    assertThat(spec.input()).containsEntry("k", "v");
    assertThat(new TestReport(true, RunStatus.SUCCEEDED, List.of()).assertions()).isEmpty();
  }
}
