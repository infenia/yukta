// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

/** The node context a plugin reads instead of the engine's context keys. */
@NoArgsConstructor
class NodeContextTest {

  @Test
  void readsWhatTheEngineWrote() {
    final AtomicInteger beats = new AtomicInteger();
    final List<String> lines = new CopyOnWriteArrayList<>();
    final Context engine =
        Context.of("sessionId", "s1", "workflowId", "w1", "executionId", "e1", "nodeId", "n1")
            .put("tenant", "t1")
            .put("payload", Map.of("pr", 1))
            .put(WorkflowContext.HEARTBEAT_KEY, (Runnable) beats::incrementAndGet)
            .put(
                WorkflowContext.LOG_SINK_KEY,
                (PluginLogSink) (stream, line, level) -> lines.add(line));

    StepVerifier.create(NodeContext.current().contextWrite(engine))
        .assertNext(node -> {
          assertThat(node.sessionId()).isEqualTo("s1");
          assertThat(node.workflowId()).isEqualTo("w1");
          assertThat(node.executionId()).isEqualTo("e1");
          assertThat(node.nodeId()).isEqualTo("n1");
          assertThat(node.tenant()).isEqualTo("t1");
          assertThat(node.runPayload()).isEqualTo(Map.of("pr", 1));
          assertThat(node.inRun()).isTrue();
          node.heartbeat().run();
          node.log().line("stdout", "hi", null);
        })
        .verifyComplete();
    assertThat(beats).hasValue(1);
    assertThat(lines).containsExactly("hi");
  }

  @Test
  void outsideRunEveryIdIsNullAndTheCallbacksDoNothing() {
    final NodeContext none = NodeContext.from(Context.of("heartbeat", "not a callback"));
    assertThat(none.executionId()).isNull();
    assertThat(none.runPayload()).isNull();
    assertThat(none.log()).isSameAs(PluginLogSink.NOOP);
    assertThat(none.inRun()).isFalse();
    assertThat(NodeContext.from(Context.of("executionId", "e1")).inRun()).isFalse();
    assertThat(
            NodeContext.from(
                    Context.of(
                        WorkflowContext.HEARTBEAT_KEY, "x", WorkflowContext.LOG_SINK_KEY, "y"))
                .log())
        .isSameAs(PluginLogSink.NOOP);
    NodeContext.NONE.heartbeat().run();
  }

  @Test
  void callbacksAreRequired() {
    assertThatThrownBy(() -> new NodeContext(null, null, null, null, null, null, null, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new NodeContext(null, null, null, null, null, null, () -> {}, null))
        .isInstanceOf(NullPointerException.class);
  }
}
