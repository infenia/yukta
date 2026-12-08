// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.review;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.SupervisorScope;
import com.infenia.yukta.plugin.control.engine.Cause;
import com.infenia.yukta.plugin.control.engine.Directive;
import java.util.UUID;
import reactor.core.publisher.Flux;

/** A supervisor for tests: plain commands, and the scope the fixtures attach it with. */
@FunctionalInterface
public interface TestSupervisor extends ExecutionSupervisor {

  /** The scope of a supervisor that names none; {@link PipelineReviewer} asks it about all. */
  SupervisorScope UNSCOPED = new SupervisorScope.Session("s");

  /**
   * What it owns.
   *
   * @return session {@code s} by default
   */
  default SupervisorScope scope() {
    return UNSCOPED;
  }

  @Override
  default String engineType() {
    return "test";
  }

  /**
   * The commands it sends, each as the answer to an event.
   *
   * @param events the events
   * @return the commands; none by default
   */
  default Flux<ExecutionControlCommand> supervise(final Flux<ExecutionEvent> events) {
    return events.thenMany(Flux.empty());
  }

  @Override
  default Flux<Directive.Command> directives(final Flux<ExecutionEvent> events) {
    return supervise(events)
        .map(command ->
            new Directive.Command(
                UUID.randomUUID().toString(), command, Cause.event("e"), null, null));
  }
}
