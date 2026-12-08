// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

import com.infenia.yukta.plugin.control.engine.SupervisorEngineFactory;
import com.infenia.yukta.plugin.core.ConfigField;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** The common settings are one list that the schema, the keys and the capabilities share. */
@NoArgsConstructor
class SupervisorCommonSettingsTest {

  @Test
  void schemaNamesTheCommonKeys() {
    assertThat(SupervisorCommonSettings.KEYS)
        .containsExactlyInAnyOrder(
            "allowedCommands",
            "canAnswer",
            "maxRisk",
            "observeInternal",
            "operatorAccess",
            "initiative",
            "maxInitiativePerMinute",
            "onReviewTimeout");
  }

  @Test
  void allowedCommandsOffersEveryCommandName() {
    final ConfigField field =
        SupervisorCommonSettings.SCHEMA.stream()
            .filter(f -> "allowedCommands".equals(f.name()))
            .findFirst()
            .orElseThrow();

    assertThat(field.options()).isEqualTo(SupervisorCapabilities.commandNames());
    assertThat(field.options()).contains("run.pause", "input.answer");
  }

  @Test
  void engineFactoryWithoutOverridesAllowsEveryCommandAndHasNoPresets() {
    final SupervisorEngineFactory factory = mock(SupervisorEngineFactory.class, CALLS_REAL_METHODS);

    assertThat(factory.defaultAllowedCommands()).containsExactly("*");
    assertThat(factory.presets()).isEmpty();
    assertThat(factory.contractVersion()).isEqualTo(SupervisorContract.VERSION);
  }

  @Test
  void descriptorKeepsAnImmutableExample() {
    final SupervisorDescriptor descriptor =
        new SupervisorDescriptor(
            "n", "d", "u", SupervisorCategory.RULES, java.util.Optional.empty(), null);

    assertThat(descriptor.exampleSettings()).isEqualTo(Map.of());
  }
}
