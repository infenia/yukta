// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.engine;

import com.infenia.yukta.plugin.control.Supervisor;
import com.infenia.yukta.plugin.control.SupervisorCapabilities;
import com.infenia.yukta.plugin.control.SupervisorCategory;
import com.infenia.yukta.plugin.control.SupervisorCommonSettings;
import com.infenia.yukta.plugin.control.SupervisorDescriptor;
import com.infenia.yukta.plugin.control.SupervisorPreset;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.core.ConfigField;
import com.infenia.yukta.service.review.ExecutionSupervisor;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Makes supervisors of one kind from profiles. The server makes one from each engine ({@link
 * EngineSupervisorFactory}); it is not an extension point.
 */
public interface SupervisorFactory {

  /**
   * The kind of supervisor this factory makes, as written in {@link Supervisor#type()}.
   *
   * @return the type name
   */
  String type();

  /**
   * Makes a supervisor from a profile.
   *
   * @param profile the profile
   * @return the supervisor
   * @throws IllegalArgumentException if the settings are invalid; the message is shown to the
   *     caller, so it must not repeat a secret
   */
  ExecutionSupervisor create(Supervisor profile);

  /**
   * Checks a profile without keeping anything. The default makes a supervisor and drops it, which
   * is right while {@link #create} only reads settings; override it when {@code create} opens a
   * client or a connection, so that saving a profile does not leak one.
   *
   * @param profile the profile
   * @throws IllegalArgumentException if the settings are invalid
   */
  default void validate(final Supervisor profile) {
    create(profile);
  }

  /**
   * The commands a supervisor of this type may send when its settings do not say.
   *
   * @return the op names; {@link SupervisorCapabilities#ALL_COMMANDS} by default
   */
  default Set<String> defaultAllowedCommands() {
    return SupervisorCapabilities.ALL_COMMANDS;
  }

  /**
   * What the catalog shows about this type. The default is a bare entry named after the type;
   * override it to give the type a description, a category and an example.
   *
   * @return the descriptor
   */
  default SupervisorDescriptor describe() {
    return new SupervisorDescriptor(
        type(), "", "", SupervisorCategory.ON_THIS_SERVER, Optional.empty(), Map.of());
  }

  /**
   * The signals a supervisor of this type is told, for the catalog. The default is events only.
   *
   * @return the signal kinds
   */
  default Set<Signal.Kind> signals() {
    return Set.of(Signal.Kind.EVENT);
  }

  /**
   * Whether a supervisor of this type may act on its own (with no triggering signal), for the
   * catalog. The default is no.
   *
   * @return true if it may
   */
  default boolean canInitiate() {
    return false;
  }

  /**
   * The settings this type reads, besides the common ones in {@link SupervisorCommonSettings}.
   * Saving a supervisor refuses a key that is in neither (keys match exactly), and a value of the
   * wrong type. A type with no settings returns an empty list.
   *
   * @return the fields
   */
  List<ConfigField> getConfigSchema();

  /**
   * Ready-made settings for this type.
   *
   * @return the presets; none by default
   */
  default List<SupervisorPreset> presets() {
    return List.of();
  }
}
