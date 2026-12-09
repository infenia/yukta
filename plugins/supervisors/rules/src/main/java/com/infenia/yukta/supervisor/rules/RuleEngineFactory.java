// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import com.infenia.yukta.plugin.control.Supervisor;
import com.infenia.yukta.plugin.control.SupervisorCapabilities;
import com.infenia.yukta.plugin.control.SupervisorCategory;
import com.infenia.yukta.plugin.control.SupervisorPreset;
import com.infenia.yukta.plugin.control.engine.EngineConfig;
import com.infenia.yukta.plugin.control.engine.EngineContext;
import com.infenia.yukta.plugin.control.engine.EngineDescriptor;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.control.engine.SupervisorEngineFactory;
import com.infenia.yukta.plugin.core.ConfigField;
import com.infenia.yukta.plugin.core.UiDesign;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.NoArgsConstructor;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.stereotype.Component;

/**
 * Makes rule engines. The settings are the rule document as JSON: {@code {"rules": [...]}}, read
 * strictly, next to the settings every engine shares.
 *
 * <p>The rules are read with Jackson, which needs the record components of {@link RuleSet} and its
 * nested records; AOT cannot see that, so without the binding hint a native image answers every
 * {@code PUT /api/v1/supervisors/{id}} of a rules supervisor with 500.
 */
@Component
@RegisterReflectionForBinding(RuleSet.class)
@NoArgsConstructor
@SuppressWarnings("PMD.AvoidFieldNameMatchingMethodName") // TYPE is the id that type() gives
public class RuleEngineFactory implements SupervisorEngineFactory {

  /** The engine type. */
  public static final String TYPE = "rules";

  @Override
  public String type() {
    return TYPE;
  }

  @Override
  public void validate(final EngineConfig config) {
    // the constructor checks every rule; nothing runs until the engine is subscribed
    create(config, EngineContext.detached(TYPE));
  }

  @Override
  public RuleEngine create(final EngineConfig config, final EngineContext context) {
    return new RuleEngine(
        RuleEngine.read(config.settings()),
        SupervisorCapabilities.from(new Supervisor(context.self(), TYPE, config.settings(), false)),
        context);
  }

  @Override
  public EngineDescriptor describe() {
    return new EngineDescriptor(
        "Rules",
        "Reacts to events and timers with rules written in JSON: when an event matches, it sends a"
            + " command, answers an input request or refuses a command.",
        Set.of(Signal.Kind.EVENT, Signal.Kind.TICK, Signal.Kind.REVIEW),
        true,
        SupervisorCategory.RULES,
        "Use it for exact, repeatable cases such as pausing a workflow after repeated failures or"
            + " refusing a dangerous stop.",
        Optional.of(new UiDesign("blue", "rule", "Rules", 140, 80)),
        RuleEngine.EXAMPLE);
  }

  @Override
  public List<ConfigField> getConfigSchema() {
    return RuleEngine.SCHEMA;
  }

  @Override
  public List<SupervisorPreset> presets() {
    return RulePresets.ALL;
  }
}
