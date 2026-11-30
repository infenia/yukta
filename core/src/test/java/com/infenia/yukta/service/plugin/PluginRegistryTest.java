// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.plugin.core.Plugin;
import com.infenia.yukta.plugin.core.PluginSource;
import java.util.List;
import java.util.stream.Stream;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/** Unit tests for {@link PluginRegistry}. */
@SpringJUnitConfig(LocalValidatorFactoryBean.class)
@NoArgsConstructor
@SuppressWarnings("PMD.TooManyMethods")
class PluginRegistryTest {

  private static final String REGISTERED = "registered";

  /** Test plugin type identifier. */
  private static final String TEST_TYPE = "test-type";

  @BeforeEach
  void setUp() {
    try (LocalValidatorFactoryBean validatorFactoryBean = new LocalValidatorFactoryBean()) {
      validatorFactoryBean.afterPropertiesSet();
    }
  }

  @Test
  void closeClosesEveryPlugin_evenWhenOneFails() {
    final Plugin failing = mock(Plugin.class);
    when(failing.getType()).thenReturn("a-plugin");
    org.mockito.Mockito.doThrow(new IllegalStateException("stuck")).when(failing).close();
    final Plugin other = mock(Plugin.class);
    when(other.getType()).thenReturn("b-plugin");
    final PluginRegistry registry = new PluginRegistry(List.of(failing, other));

    registry.close();

    org.mockito.Mockito.verify(failing).close();
    org.mockito.Mockito.verify(other).close();
  }

  @Test
  void testConstructorWithSinglePlugin() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn("test-plugin");

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));

    assertThat(registry.contains("test-plugin")).isTrue();
    assertThat(registry.get("test-plugin")).isNotNull();
  }

  @Test
  void testConstructorWithMultiplePlugins() {
    final Plugin firstPlugin = mock(Plugin.class);
    when(firstPlugin.getType()).thenReturn("type-1");
    final Plugin secondPlugin = mock(Plugin.class);
    when(secondPlugin.getType()).thenReturn("type-2");
    final Plugin thirdPlugin = mock(Plugin.class);
    when(thirdPlugin.getType()).thenReturn("type-3");

    final PluginRegistry registry =
        new PluginRegistry(List.of(firstPlugin, secondPlugin, thirdPlugin));

    assertThat(registry.listPlugins().size()).isEqualTo(3);
    assertThat(registry.contains("type-1")).isTrue();
    assertThat(registry.contains("type-2")).isTrue();
    assertThat(registry.contains("type-3")).isTrue();
  }

  @Test
  void testConstructorWithEmptyPluginList() {
    final PluginRegistry registry = new PluginRegistry(List.of());

    assertThat(registry.listPlugins().isEmpty()).isTrue();
    assertThat(registry.contains("any-type")).isFalse();
    assertThat(registry.get("any-type")).isNull();
  }

  @Test
  void testGetWithRegisteredType() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn("my-plugin");

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));
    final Plugin retrieved = registry.get("my-plugin");

    assertThat(retrieved).isNotNull();
    assertThat(retrieved).isEqualTo(mockPlugin);
  }

  @Test
  void testGetWithUnregisteredType() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn(REGISTERED);

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));
    final Plugin retrieved = registry.get("non-existent");

    assertThat(retrieved).isNull();
  }

  @Test
  void testFindReturnsRegisteredPlugin() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn("findable");

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));

    assertThat(registry.find("findable")).contains(mockPlugin);
  }

  @Test
  void testFindReturnsEmptyForUnknownType() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn(REGISTERED);

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));

    assertThat(registry.find("non-existent")).isEmpty();
  }

  @Test
  void testFindReturnsEmptyForNullType() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn(REGISTERED);

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));

    assertThat(registry.find(null)).isEmpty();
  }

  @Test
  void testContainsWithRegisteredType() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn("registered-type");

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));

    assertThat(registry.contains("registered-type")).isTrue();
  }

  @Test
  void testContainsWithUnregisteredType() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn(REGISTERED);

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));

    assertThat(registry.contains("non-existent")).isFalse();
  }

  @Test
  void testListPluginsReturnsAllPlugins() {
    final Plugin firstPlugin = mock(Plugin.class);
    when(firstPlugin.getType()).thenReturn("type1");
    final Plugin secondPlugin = mock(Plugin.class);
    when(secondPlugin.getType()).thenReturn("type2");
    final Plugin thirdPlugin = mock(Plugin.class);
    when(thirdPlugin.getType()).thenReturn("type3");

    final PluginRegistry registry =
        new PluginRegistry(List.of(firstPlugin, secondPlugin, thirdPlugin));
    final List<Plugin> plugins = registry.listPlugins();

    assertThat(plugins).hasSize(3);
    assertThat(plugins.contains(firstPlugin)).isTrue();
    assertThat(plugins.contains(secondPlugin)).isTrue();
    assertThat(plugins.contains(thirdPlugin)).isTrue();
  }

  @Test
  void testListPluginsReturnsImmutableCopy() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn("plugin");

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));
    final List<Plugin> plugins = registry.listPlugins();

    assertThatThrownBy(() -> plugins.add(mock(Plugin.class)))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void testListPluginsEmptyRegistry() {
    final PluginRegistry registry = new PluginRegistry(List.of());
    final List<Plugin> plugins = registry.listPlugins();

    assertThat(plugins.isEmpty()).isTrue();
    assertThatThrownBy(() -> plugins.add(mock(Plugin.class)))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void testRegistry() {
    final Plugin mockPlugin = mock(Plugin.class);
    when(mockPlugin.getType()).thenReturn(TEST_TYPE);

    final PluginRegistry registry = new PluginRegistry(List.of(mockPlugin));

    assertThat(registry.contains(TEST_TYPE)).isTrue();
    assertThat(registry.contains("unknown")).isFalse();
    assertThat(registry.get(TEST_TYPE)).isNotNull();
    assertThat(registry.get("unknown")).isNull();

    final List<Plugin> plugins = registry.listPlugins();
    assertThat(plugins).hasSize(1);
    assertThat(plugins.get(0).getType()).isEqualTo(TEST_TYPE);
  }

  @Test
  void testMultiplePlugins() {
    final Plugin firstPlugin = mock(Plugin.class);
    when(firstPlugin.getType()).thenReturn("type1");
    final Plugin secondPlugin = mock(Plugin.class);
    when(secondPlugin.getType()).thenReturn("type2");

    final PluginRegistry registry = new PluginRegistry(List.of(firstPlugin, secondPlugin));

    assertThat(registry.listPlugins().size()).isEqualTo(2);
    assertThat(registry.contains("type1")).isTrue();
    assertThat(registry.contains("type2")).isTrue();
  }

  @Test
  void testDuplicatePluginTypeFailsFast() {
    final Plugin first = mock(Plugin.class);
    when(first.getType()).thenReturn("dup");
    final Plugin second = mock(Plugin.class);
    when(second.getType()).thenReturn("dup");

    assertThatThrownBy(() -> new PluginRegistry(List.of(first, second)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Duplicate plugin type 'dup'");
  }

  @Test
  void springConstructor_readsTheSourcesFromTheProvider() {
    @SuppressWarnings("unchecked")
    final ObjectProvider<PluginSource> provider = mock(ObjectProvider.class);
    final PluginSource source = () -> List.of(plugin("FROM_SOURCE"));
    when(provider.orderedStream()).thenReturn(Stream.of(source));

    final PluginRegistry registry =
        new PluginRegistry(List.of(plugin("BEAN")), List.of(), provider);

    assertThat(registry.contains("FROM_SOURCE")).isTrue();
  }

  @Test
  void sourcePlugin_isRegisteredWithoutTheEnableList() {
    final Plugin builtIn = plugin("BUILT_IN");
    final Plugin external = plugin("EXTERNAL");

    final PluginRegistry registry =
        new PluginRegistry(List.of(builtIn), List.of(), List.of(() -> List.of(external)));

    assertThat(registry.contains("EXTERNAL")).isTrue();
    assertThat(registry.contains("BUILT_IN")).isTrue();
  }

  @Test
  void sourcePlugin_mayNotShadowAnEnabledPlugin() {
    final Plugin builtIn = plugin("SHARED");
    final Plugin external = plugin("SHARED");

    assertThatThrownBy(
            () -> new PluginRegistry(List.of(builtIn), List.of(), List.of(() -> List.of(external))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Plugin type 'SHARED'")
        .hasMessageContaining("is already used by");
  }

  @Test
  void sourcePlugin_mayNotTakeTheTypeOfDisabledPlugin() {
    final Plugin restricted = plugin("RESTRICTED");
    when(restricted.isRestricted()).thenReturn(true);
    final Plugin external = plugin("RESTRICTED");

    assertThatThrownBy(() ->
            new PluginRegistry(List.of(restricted), List.of(), List.of(() -> List.of(external))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("is already used by");
  }

  @Test
  void sourcePlugin_builtForAnotherSpi_failsStartup() {
    final Plugin external = plugin("OLD_EXTERNAL");
    when(external.apiVersion()).thenReturn("2.0");

    assertThatThrownBy(() ->
            new PluginRegistry(List.of(plugin("ANY")), List.of(), List.of(() -> List.of(external))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Plugin 'OLD_EXTERNAL'");
  }

  private static Plugin plugin(final String type) {
    final Plugin plugin = mock(Plugin.class);
    when(plugin.getType()).thenReturn(type);
    return plugin;
  }

  @Test
  void pluginBuiltForAnotherSpiMajor_failsStartupNamingIt() {
    final Plugin plugin = mock(Plugin.class);
    when(plugin.getType()).thenReturn("OLD");
    when(plugin.apiVersion()).thenReturn("0.9");

    assertThatThrownBy(() -> new PluginRegistry(List.of(plugin)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Plugin 'OLD'")
        .hasMessageContaining("built for SPI 0.9");
  }

  @Test
  void testStubsAreFoundButNotListed() {
    final Plugin stub = mock(Plugin.class);
    when(stub.getType()).thenReturn("TEST_STUB_X");
    final Plugin real = mock(Plugin.class);
    when(real.getType()).thenReturn("REAL");
    final PluginRegistry withStub = new PluginRegistry(List.of(stub, real));

    assertThat(withStub.get("TEST_STUB_X")).isSameAs(stub);
    assertThat(withStub.listPlugins()).containsExactly(real);
  }
}
