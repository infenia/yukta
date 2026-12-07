// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import com.infenia.yukta.plugin.control.ControlRequest;
import com.infenia.yukta.plugin.control.Decision;
import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.SupervisorCapabilities;
import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.EngineContext;
import com.infenia.yukta.plugin.control.engine.EngineReads;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.input.InputRisk;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Runs a {@link RuleEngine} on plain events and reviews, as the server would. */
final class RuleHarness implements EngineContext {

  private final Clock clock;
  private final RuleEngine engine;
  private EngineReads reads = EngineReads.NONE;

  /* default */ RuleHarness(final RuleSet rules, final Clock clock) {
    this(
        rules,
        clock,
        new SupervisorCapabilities(SupervisorCapabilities.ALL_COMMANDS, false, InputRisk.LOW));
  }

  /* default */ RuleHarness(
      final RuleSet rules, final Clock clock, final SupervisorCapabilities capabilities) {
    this.clock = clock;
    this.engine = new RuleEngine(rules, capabilities, this);
  }

  /* default */ void readsFrom(final EngineReads given) {
    reads = given;
  }

  /* default */ Optional<String> warning() {
    return engine.warning();
  }

  /* default */ Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
    return directives(engine, events);
  }

  /* default */ static Flux<Directive.Command> directives(
      final RuleEngine engine, final Flux<ExecutionEvent> events) {
    final AtomicLong seq = new AtomicLong();
    return engine
        .run(
            events.map(event -> {
              final String id = "e" + seq.incrementAndGet();
              return new Signal.Event(id, id, event);
            }))
        .ofType(Directive.Command.class);
  }

  /* default */ Flux<ExecutionControlCommand> supervise(final Flux<ExecutionEvent> events) {
    return directives(events).map(Directive.Command::command);
  }

  /* default */ Mono<Decision> review(final ControlRequest request) {
    return engine
        .run(Flux.just(new Signal.Review("r1", request, reviewTimeout())))
        .ofType(Directive.ReviewVerdict.class)
        .next()
        .map(v ->
            switch (v.verdict()) {
              case ALLOW -> Decision.ALLOW;
              case DENY -> Decision.deny(v.reason());
              case REQUIRE_APPROVAL -> Decision.requireApproval(v.reason(), v.approval());
            });
  }

  @Override
  public String self() {
    return "rules";
  }

  @Override
  public Flux<Instant> ticks(final Duration period) {
    return Flux.interval(period).map(_ -> clock.instant());
  }

  @Override
  public Map<String, Object> state() {
    return new ConcurrentHashMap<>();
  }

  @Override
  public Clock clock() {
    return clock;
  }

  @Override
  public EngineReads reads() {
    return reads;
  }
}
