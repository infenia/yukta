// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import reactor.core.publisher.Flux;

/**
 * All an engine can reach. It has no handle to the dispatcher, the gateway or the stores.
 *
 * @since 0.1.0
 */
public interface EngineContext {

  /**
   * The supervisor this engine decides for.
   *
   * @return its id
   */
  String self();

  /**
   * A timer, for an engine whose settings ask for a period.
   *
   * @param period the period
   * @return one element per period
   */
  Flux<Instant> ticks(Duration period);

  /**
   * The time source. An engine that reads the time from here behaves the same in a replay.
   *
   * @return the clock
   */
  default Clock clock() {
    return Clock.systemUTC();
  }

  /**
   * A context with no server behind it: no ticks and nothing to read. For checking settings.
   *
   * @param self the supervisor id
   * @return the context
   */
  static EngineContext detached(final String self) {
    return new EngineContext() {
      @Override
      public String self() {
        return self;
      }

      @Override
      public Flux<Instant> ticks(final Duration period) {
        return Flux.never();
      }
    };
  }

  /**
   * How long the server waits for the answer to a {@link Signal.Review} ({@code
   * yukta.supervisor.review-timeout}).
   *
   * @return the limit
   */
  default Duration reviewTimeout() {
    return Duration.ofSeconds(5);
  }

  /**
   * What the engine may read: the executions and open input requests of what its supervisor owns.
   *
   * @return the reads; empty until the supervisor is attached
   */
  default EngineReads reads() {
    return EngineReads.NONE;
  }
}
