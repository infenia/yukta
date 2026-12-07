// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.plugin.control.Supervisor;
import com.infenia.yukta.plugin.control.engine.EngineConfig;
import com.infenia.yukta.plugin.control.engine.EngineContext;
import com.infenia.yukta.plugin.control.engine.EngineDescriptor;
import com.infenia.yukta.plugin.control.engine.EngineReads;
import com.infenia.yukta.plugin.control.engine.ReadsAware;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.control.engine.SupervisorEngine;
import com.infenia.yukta.plugin.control.engine.SupervisorEngineFactory;
import com.infenia.yukta.plugin.core.ConfigField;
import com.infenia.yukta.plugin.input.InputRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/** What the factory hands an engine: its name, state, ticks and the reads of the attachment. */
class EngineSupervisorFactoryContextTest {

  private static SupervisorEngineFactory capturing(final AtomicReference<EngineContext> seen) {
    return new SupervisorEngineFactory() {
      @Override
      public String type() {
        return "t";
      }

      @Override
      public EngineDescriptor describe() {
        return new EngineDescriptor("T", "test", Set.of(Signal.Kind.EVENT), false);
      }

      @Override
      public List<ConfigField> getConfigSchema() {
        return List.of();
      }

      @Override
      public void validate(final EngineConfig config) {
        // anything goes
      }

      @Override
      public SupervisorEngine create(final EngineConfig config, final EngineContext context) {
        seen.set(context);
        return signals -> Flux.never();
      }
    };
  }

  @Test
  void theFactoryGivesTheEngineItsNameStateTicksAndTheReadsOfTheAttachment() {
    final AtomicReference<EngineContext> seen = new AtomicReference<>();
    final EngineSupervisorFactory factory =
        new EngineSupervisorFactory(capturing(seen), java.time.Duration.ofSeconds(7));
    final var made = factory.create(new Supervisor("sup", "t", Map.of(), false));
    final EngineContext context = seen.get();

    assertThat(factory.presets()).isEmpty();
    assertThat(context.self()).isEqualTo("sup");
    assertThat(context.reviewTimeout()).hasSeconds(7);
    context.state().put("k", 1);
    assertThat(context.state()).containsEntry("k", 1);
    StepVerifier.create(context.ticks(Duration.ofMillis(1)).take(1))
        .expectNextCount(1)
        .verifyComplete();

    final EngineReads.RunView run = new EngineReads.RunView("s", "e1", "w", "RUNNING", null);
    ((ReadsAware) made)
        .readsFrom(
            new EngineReads() {
              @Override
              public Flux<RunView> executions(final String status, final int limit) {
                return Flux.just(run);
              }

              @Override
              public Flux<InputRequest> openInputs(final int limit) {
                return Flux.empty();
              }
            });
    StepVerifier.create(context.reads().executions(null, 1)).expectNext(run).verifyComplete();
    StepVerifier.create(context.reads().openInputs(1)).verifyComplete();
    StepVerifier.create(context.reads().held()).verifyComplete();
  }
}
