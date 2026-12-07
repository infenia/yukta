// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator.assembly;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.plugin.core.NodeContext;
import com.infenia.yukta.plugin.core.PluginLogSink;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** What the engine writes for a node is what a plugin reads through {@link NodeContext}. */
@NoArgsConstructor
class NodeContextKeysTest {

  @Test
  void theEnginesContextReadsAsNodeContext() {
    final Runnable beat = () -> {};
    final PluginLogSink sink = (stream, line, level) -> {};
    final NodeContext node =
        NodeContext.from(
            new ExecutionContextBuilder()
                .sessionId("s1")
                .workflowId("w1")
                .executionId("e1")
                .nodeId("n1")
                .payload(Map.of("pr", 1))
                .heartbeat(beat)
                .logSink(sink)
                .build());

    assertThat(node)
        .isEqualTo(new NodeContext("s1", "w1", "e1", "n1", null, Map.of("pr", 1), beat, sink));
  }
}
