// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.engine;

import com.infenia.yukta.plugin.control.Supervisor;
import com.infenia.yukta.plugin.control.SupervisorContract;
import com.infenia.yukta.plugin.control.SupervisorDescriptor;
import com.infenia.yukta.plugin.control.SupervisorPreset;
import com.infenia.yukta.plugin.control.engine.EngineConfig;
import com.infenia.yukta.plugin.control.engine.EngineContext;
import com.infenia.yukta.plugin.control.engine.EngineDescriptor;
import com.infenia.yukta.plugin.control.engine.EngineReads;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.control.engine.SupervisorEngineFactory;
import com.infenia.yukta.plugin.core.ConfigField;
import com.infenia.yukta.plugin.input.InputRequest;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import reactor.core.publisher.Flux;

/**
 * Offers a {@link SupervisorEngineFactory} as a {@link SupervisorFactory}, so an engine is saved,
 * attached and hosted like every other supervisor type. Register one bean per engine.
 */
public final class EngineSupervisorFactory implements SupervisorFactory {

  private final SupervisorEngineFactory engines;

  private final Duration reviewTimeout;

  /**
   * Wraps an engine factory.
   *
   * @param engines the engine factory
   * @param reviewTimeout how long an engine has to answer a review
   */
  public EngineSupervisorFactory(
      final SupervisorEngineFactory engines, final Duration reviewTimeout) {
    if (engines.contractVersion() > SupervisorContract.VERSION) {
      throw new IllegalStateException(
          "Engine "
              + engines.type()
              + " needs supervisor contract "
              + engines.contractVersion()
              + "; this server supports "
              + SupervisorContract.VERSION);
    }
    this.engines = engines;
    this.reviewTimeout = reviewTimeout;
  }

  @Override
  public String type() {
    return engines.type();
  }

  @Override
  public void validate(final Supervisor profile) {
    engines.validate(new EngineConfig(profile.settings()));
  }

  @Override
  public EngineBackedSupervisor create(final Supervisor profile) {
    final Map<String, Object> state = new ConcurrentHashMap<>();
    final AtomicReference<EngineReads> reads = new AtomicReference<>(EngineReads.NONE);
    final EngineReads delegating =
        new EngineReads() {
          @Override
          public Flux<RunView> executions(final String status, final int limit) {
            return reads.get().executions(status, limit);
          }

          @Override
          public Flux<InputRequest> openInputs(final int limit) {
            return reads.get().openInputs(limit);
          }

          @Override
          public Flux<String> held() {
            return reads.get().held();
          }
        };
    final EngineContext context =
        new EngineContext() {
          @Override
          public String self() {
            return profile.id();
          }

          @Override
          public Flux<Instant> ticks(final Duration period) {
            return Flux.interval(period).map(n -> Instant.now());
          }

          @Override
          @SuppressFBWarnings(
              value = "EI_EXPOSE_REP",
              justification = "the engine's own state store, which it is meant to change")
          public Map<String, Object> state() {
            return state;
          }

          @Override
          public Duration reviewTimeout() {
            return reviewTimeout;
          }

          @Override
          public EngineReads reads() {
            return delegating;
          }
        };
    return new EngineBackedSupervisor(
        profile.id(),
        engines.type(),
        engines.create(new EngineConfig(profile.settings()), context),
        engines.describe().drivers(),
        reviewTimeout,
        reads::set);
  }

  @Override
  public Set<String> defaultAllowedCommands() {
    return engines.defaultAllowedCommands();
  }

  @Override
  public List<SupervisorPreset> presets() {
    return engines.presets();
  }

  @Override
  public Set<Signal.Kind> signals() {
    return engines.describe().drivers();
  }

  @Override
  public boolean canInitiate() {
    return engines.describe().canInitiate();
  }

  @Override
  public SupervisorDescriptor describe() {
    final EngineDescriptor engine = engines.describe();
    return new SupervisorDescriptor(
        engine.name(),
        engine.description(),
        engine.usagePattern(),
        engine.category(),
        engine.uiDesign(),
        engine.exampleSettings());
  }

  @Override
  public List<ConfigField> getConfigSchema() {
    return engines.getConfigSchema();
  }
}
