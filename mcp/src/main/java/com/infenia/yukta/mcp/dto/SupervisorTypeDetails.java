// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.infenia.yukta.plugin.core.ConfigField;
import java.util.List;
import java.util.Map;

/**
 * Details of a supervisor type, with the settings it takes.
 *
 * @param type the type name
 * @param displayName the name shown to people
 * @param description what it does
 * @param usagePattern when to use it
 * @param category the catalog category
 * @param configSchema the settings of the type: name, type, required, default, options
 * @param commonSchema the settings every type takes
 * @param defaultAllowedCommands the commands allowed when the settings do not say; {@code *} is
 *     every command
 * @param exampleSettings settings that pass validation
 * @param signals the signals a supervisor of this type is told, such as {@code EVENT}, {@code TICK}
 * @param canInitiate whether it may act on its own
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SupervisorTypeDetails(
    String type,
    String displayName,
    String description,
    String usagePattern,
    String category,
    List<ConfigField> configSchema,
    List<ConfigField> commonSchema,
    List<String> defaultAllowedCommands,
    Map<String, Object> exampleSettings,
    List<String> signals,
    boolean canInitiate) {

  /** Keeps immutable copies. */
  public SupervisorTypeDetails {
    configSchema = List.copyOf(configSchema);
    commonSchema = List.copyOf(commonSchema);
    defaultAllowedCommands = List.copyOf(defaultAllowedCommands);
    exampleSettings = Map.copyOf(exampleSettings);
    signals = List.copyOf(signals);
  }
}
