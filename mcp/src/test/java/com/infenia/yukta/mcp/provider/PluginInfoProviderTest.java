// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.mcp.dto.PluginCreationGuide;
import com.infenia.yukta.mcp.dto.PluginDetails;
import com.infenia.yukta.mcp.dto.PluginSummary;
import com.infenia.yukta.plugin.core.ConfigField;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.Plugin;
import com.infenia.yukta.plugin.core.PluginCategory;
import com.infenia.yukta.plugin.core.PluginDescriptor;
import com.infenia.yukta.service.plugin.PluginRegistry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PluginInfoProviderTest {

  private PluginInfoProvider provider;
  private PluginRegistry registry;

  @BeforeEach
  void setUp() {
    registry = mock(PluginRegistry.class);
    provider = new PluginInfoProvider(registry);
  }

  @Test
  void testListPlugins() {
    Plugin plugin = mock(Plugin.class);
    when(plugin.getType()).thenReturn("test-plugin");
    when(plugin.getCategory()).thenReturn(PluginCategory.PROCESSOR);
    when(registry.listPlugins()).thenReturn(List.of(plugin));

    List<PluginSummary> plugins = provider.listPlugins();
    assertEquals(1, plugins.size());
    assertEquals("test-plugin", plugins.get(0).type());
  }

  @Test
  void testDisabledPluginsAreListedWithHowToEnableThem() {
    Plugin off = mock(Plugin.class);
    when(off.getType()).thenReturn("LLM_TEST");
    when(off.getCategory()).thenReturn(PluginCategory.PROCESSOR);
    when(off.getTier()).thenReturn(com.infenia.yukta.plugin.core.PluginTier.SPECIFIC);
    when(off.isRestricted()).thenReturn(true);
    when(registry.listPlugins()).thenReturn(List.of());
    when(registry.listDisabled()).thenReturn(List.of(off));
    when(registry.enableHint("LLM_TEST")).thenReturn("set it");

    List<PluginSummary> plugins = provider.listPlugins();

    assertEquals(1, plugins.size());
    assertEquals(false, plugins.get(0).enabled());
    assertEquals("set it", plugins.get(0).enableWith());
    assertEquals(true, plugins.get(0).restricted());
  }

  @Test
  void testDetailsOfDisabledPluginSayHowToEnableIt() {
    Plugin off = mock(Plugin.class);
    when(off.getType()).thenReturn("LLM_TEST");
    when(off.getCategory()).thenReturn(PluginCategory.PROCESSOR);
    when(off.describe()).thenReturn(new PluginDescriptor("desc", "pattern", Optional.empty()));
    when(off.getOutputPorts(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
    when(registry.get("LLM_TEST")).thenReturn(null);
    when(registry.getDisabled("LLM_TEST")).thenReturn(off);
    when(registry.enableHint("LLM_TEST")).thenReturn("set it");

    PluginDetails details = provider.getPluginDetails("LLM_TEST", null);

    assertEquals(false, details.enabled());
    assertEquals("set it", details.enableWith());
  }

  @Test
  void testGetPluginDetails() {
    Plugin plugin = mock(Plugin.class);
    when(plugin.getType()).thenReturn("test-plugin");
    when(plugin.getCategory()).thenReturn(PluginCategory.PROCESSOR);
    when(plugin.describe()).thenReturn(new PluginDescriptor("desc", "pattern", Optional.empty()));
    when(plugin.getOutputPorts(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
    final var field = ConfigField.required("url", ConfigField.Type.STRING, "where to send");
    when(plugin.getConfigSchema()).thenReturn(List.of(field));
    when(registry.get("test-plugin")).thenReturn(plugin);

    PluginDetails details = provider.getPluginDetails("test-plugin", null);
    assertEquals("test-plugin", details.type());
    assertEquals("desc", details.description());
    assertEquals(List.of(field), details.configFields());
  }

  @Test
  void testGetPluginDetailsResolvesOutputPortsFromConfig() {
    Plugin plugin = mock(Plugin.class);
    when(plugin.getType()).thenReturn("BRANCH");
    when(plugin.getCategory()).thenReturn(PluginCategory.PROCESSOR);
    when(plugin.describe()).thenReturn(new PluginDescriptor("desc", "pattern", Optional.empty()));
    when(plugin.getOutputPorts(org.mockito.ArgumentMatchers.any())).thenReturn(List.of("default"));
    Map<String, Object> config = Map.of("routes", List.of("high", "low"));
    when(plugin.getOutputPorts(NodeConfig.of(config))).thenReturn(List.of("high", "low"));
    when(registry.get("BRANCH")).thenReturn(plugin);

    assertEquals(List.of("default"), provider.getPluginDetails("BRANCH", null).outputPorts());
    assertEquals(List.of("high", "low"), provider.getPluginDetails("BRANCH", config).outputPorts());
  }

  @Test
  void testGetPluginDetailsNotFound() {
    when(registry.get("unknown")).thenReturn(null);

    assertThrows(IllegalArgumentException.class, () -> provider.getPluginDetails("unknown", null));
  }

  @Test
  void testGetPluginCreationGuide() {
    PluginCreationGuide guide = provider.getPluginCreationGuide("all");

    assertNotNull(guide);
    assertNotNull(guide.architectureOverview());
    assertFalse(guide.architectureOverview().isEmpty());
    assertNotNull(guide.templateCode());
    assertFalse(guide.templateCode().isEmpty());
  }

  @Test
  void testGetPluginCreationGuideTrigger() {
    PluginCreationGuide guide = provider.getPluginCreationGuide("trigger");

    assertNotNull(guide);
    assertNotNull(guide.templateCode());
    assertFalse(guide.templateCode().isEmpty());
  }

  @Test
  void testGetPluginCreationGuideProcessor() {
    PluginCreationGuide guide = provider.getPluginCreationGuide("processor");

    assertNotNull(guide);
    assertNotNull(guide.templateCode());
    assertFalse(guide.templateCode().isEmpty());
  }

  @Test
  void testGetPluginCreationGuideTerminal() {
    PluginCreationGuide guide = provider.getPluginCreationGuide("terminal");

    assertNotNull(guide);
    assertNotNull(guide.templateCode());
    assertFalse(guide.templateCode().isEmpty());
  }

  @Test
  void listAiBackends_isEmptyByDefaultAndListsBeansWhenPresent() {
    assertEquals(List.of(), provider.listAiBackends());

    var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
    beans.addBean(
        "b",
        new com.infenia.yukta.plugin.ai.AiBackend() {
          @Override
          public String kind() {
            return "B";
          }

          @Override
          public String description() {
            return "d";
          }

          @Override
          public List<com.infenia.yukta.plugin.core.ConfigField> options() {
            return List.of();
          }
        });
    var withBackend =
        new PluginInfoProvider(
            registry, beans.getBeanProvider(com.infenia.yukta.plugin.ai.AiBackend.class));

    assertEquals("B", withBackend.listAiBackends().get(0).kind());
  }
}
