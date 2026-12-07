// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.infenia.yukta.plugin.core.NodeConfig;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

/** Api trigger plugin test. */
@NoArgsConstructor
class ApiTriggerPluginTest {

  @Test
  void testApiTrigger() {
    final ApiTriggerPlugin plugin = new ApiTriggerPlugin();
    final Map<String, Object> payload = Map.of("key", "value");

    StepVerifier.create(
            plugin.start(NodeConfig.of(Map.of())).contextWrite(ctx -> ctx.put("payload", payload)))
        .assertNext(message -> {
          assertEquals(payload, (Map<String, Object>) message.payload(), "Test api trigger");
        })
        .verifyComplete();
  }

  @Test
  void waitingCallersReplyKeyBecomesReplyTo() {
    final ApiTriggerPlugin plugin = new ApiTriggerPlugin();

    StepVerifier.create(
            plugin
                .start(NodeConfig.of(Map.of()))
                .contextWrite(ctx -> ctx.put("payload", Map.of("yukta.replyTo", "k1"))))
        .assertNext(message -> assertEquals("k1", message.replyTo(), "replyTo"))
        .verifyComplete();
    StepVerifier.create(plugin.start(NodeConfig.of(Map.of())))
        .assertNext(message -> assertEquals(null, message.replyTo(), "no replyTo"))
        .verifyComplete();
  }

  @Test
  void testGetType() {
    assertEquals("API_TRIGGER", new ApiTriggerPlugin().getType(), "Test get type");
  }

  @Test
  void testMetadata() {
    final ApiTriggerPlugin plugin = new ApiTriggerPlugin();
    assertEquals(
        "Emits the payload received from an API trigger.",
        plugin.describe().description(),
        "Test metadata");
    org.junit.jupiter.api.Assertions.assertTrue(
        plugin.describe().usagePattern().contains("REST API"), "Test metadata (2)");
    assertEquals(1, plugin.getOutputPorts(NodeConfig.of(Map.of())).size(), "Test metadata (3)");
    assertEquals(
        "default", plugin.getOutputPorts(NodeConfig.of(Map.of())).get(0), "Test metadata (4)");
    org.junit.jupiter.api.Assertions.assertTrue(
        plugin.describe().uiDesign().isPresent(), "Test metadata (5)");
    assertEquals(140, plugin.describe().uiDesign().get().width(), "Test metadata (6)");
    assertEquals(80, plugin.describe().uiDesign().get().height(), "Test metadata (7)");
    org.junit.jupiter.api.Assertions.assertTrue(
        plugin.describe().uiDesign().get().icon().contains("api"), "Test metadata (8)");
  }

  @Test
  void missingPayloadStartsWithEmptyPayload() {
    StepVerifier.create(new ApiTriggerPlugin().start(NodeConfig.of(Map.of())))
        .assertNext(message -> assertEquals(Map.of(), message.payload(), "Empty payload"))
        .verifyComplete();
  }

  @Test
  void testLifecycle() {
    final ApiTriggerPlugin plugin = new ApiTriggerPlugin();
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(Map.of()))).verifyComplete();
    StepVerifier.create(plugin.initialize(NodeConfig.of(Map.of()))).verifyComplete();
  }
}
