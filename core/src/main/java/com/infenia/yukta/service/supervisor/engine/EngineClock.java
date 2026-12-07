// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.engine;

import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.atomic.AtomicReference;

/** The time an engine sees: now, or the time of the event it is replaying. */
final class EngineClock implements InstantSource {

  private final AtomicReference<InstantSource> source = new AtomicReference<>(Clock.systemUTC());

  /**
   * Stands still at the time of a past event.
   *
   * @param past the time
   */
  /* default */ void replay(final Instant past) {
    source.set(InstantSource.fixed(past));
  }

  @Override
  public Instant instant() {
    return source.get().instant();
  }
}
