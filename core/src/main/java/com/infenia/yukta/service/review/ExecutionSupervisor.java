// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.review;

import com.infenia.yukta.plugin.control.ControlRequest;
import com.infenia.yukta.plugin.control.Decision;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.EngineReads;
import com.infenia.yukta.plugin.control.engine.Signal;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * A supervisor as the server runs it: the side of an engine that faces the host and the reviewer.
 * Decision makers do not implement this; they are a {@link
 * com.infenia.yukta.plugin.control.engine.SupervisorEngine} (plugin-spi).
 */
public interface ExecutionSupervisor extends AutoCloseable {

  /**
   * Names the supervisor in the audit log.
   *
   * @return the id
   */
  @SuppressWarnings("PMD.ShortMethodName")
  String id();

  /**
   * The engine type that makes the decisions, such as {@code rules}.
   *
   * @return the type name
   */
  String engineType();

  /**
   * Observes the events of what the supervisor owns and decides what to do about them.
   *
   * <p>Events caused by its own commands are not delivered back to it. A failure resubscribes with
   * a backoff and never affects the executions.
   *
   * @param events the events
   * @return the commands to apply, each with its key and cause; empty to only observe
   */
  Flux<Directive.Command> directives(Flux<ExecutionEvent> events);

  /**
   * Approves or refuses a control command before it runs.
   *
   * <p>Besides allow and deny, a review can answer {@link Decision#requireApproval}: the command is
   * then parked and runs only once an {@code APPROVAL} input request is approved.
   *
   * @param request the command and who sent it
   * @return the verdict; an error counts as a denial, except for a stop, which is allowed
   */
  default Mono<Decision> review(final ControlRequest request) {
    return Mono.just(Decision.ALLOW);
  }

  /**
   * Tells the supervisor which attachment it runs under; called before it starts.
   *
   * @param attachmentId the attachment id
   */
  default void bindTo(final String attachmentId) {
    // not every engine needs it
  }

  /**
   * Gives the supervisor what it may read; called before it starts.
   *
   * @param reads the executions and input requests it owns
   */
  default void readsFrom(final EngineReads reads) {
    // not every engine reads
  }

  /**
   * Gives the supervisor a way to ask its parents; called before it starts.
   *
   * @param consultant asks the parents
   */
  default void consultWith(final Consultant consultant) {
    // not every engine asks
  }

  /**
   * Tells the supervisor what became of one of its commands.
   *
   * @param result the outcome
   */
  default void outcome(final Signal.Result result) {
    // not every engine listens
  }

  /** Releases what the engine holds; called when the supervisor is detached. */
  @Override
  default void close() {
    // nothing to release by default
  }
}
