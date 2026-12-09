// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

import com.infenia.yukta.plugin.control.SupervisorCapabilities;
import com.infenia.yukta.plugin.control.SupervisorPreset;
import com.infenia.yukta.plugin.core.ConfigField;
import java.util.List;
import java.util.Set;

/**
 * Makes the engine of a supervisor. An engine is a plugin like a processor: it declares a
 * descriptor and a settings schema, and the supervisor holds its settings. Found as a Spring bean.
 *
 * @since 0.1.0
 */
public interface SupervisorEngineFactory {

  /**
   * The type name in the catalog, such as {@code rules}, {@code http}, {@code process}.
   *
   * @return the type
   */
  String type();

  /**
   * What the engine is.
   *
   * @return the descriptor
   */
  EngineDescriptor describe();

  /**
   * The settings, as plugins describe theirs.
   *
   * @return the schema
   */
  List<ConfigField> getConfigSchema();

  /**
   * Checks the settings when the supervisor is saved; the message never repeats a secret.
   *
   * @param config the settings
   * @throws IllegalArgumentException if they are not valid
   */
  void validate(EngineConfig config);

  /**
   * Makes the engine.
   *
   * @param config the settings
   * @param context all the engine can reach
   * @return the engine
   */
  SupervisorEngine create(EngineConfig config, EngineContext context);

  /**
   * The major version of the supervisor contract the engine is written for. The server refuses an
   * engine of a major it does not support.
   *
   * @return the version; an engine compiled against a later contract overrides it
   */
  default int contractVersion() {
    return 1;
  }

  /**
   * The commands a supervisor with this engine may send when its settings do not name any in {@code
   * allowedCommands}.
   *
   * @return the op names; {@link SupervisorCapabilities#ALL_COMMANDS} unless overridden, an empty
   *     set for an engine that is granted commands one by one
   */
  default Set<String> defaultAllowedCommands() {
    return SupervisorCapabilities.ALL_COMMANDS;
  }

  /**
   * Ready-made settings.
   *
   * @return the presets; none by default
   */
  default List<SupervisorPreset> presets() {
    return List.of();
  }
}
