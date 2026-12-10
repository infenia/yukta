// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.runtime;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;

/**
 * Starts runs in the background and remembers them until they end, so a shutdown or the loss of
 * leadership can cancel every one: new starts, restarts and resumes alike. A run that fails while
 * it is being built gives its slot back.
 */
@Slf4j
@Component
public class RunLauncher {

  /** The runs still going, by execution id. */
  private final Map<String, Disposable> live = new ConcurrentHashMap<>();

  /**
   * Builds a run and starts it. A failure of the running run is logged, never thrown.
   *
   * @param executionId the run
   * @param run builds the run; it may throw, and then the slot is given back and the throw passed
   *     on
   * @param admission the slot the run was given, or null when it has none of its own
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  public void launch(
      final String executionId,
      final Supplier<? extends Mono<?>> run,
      final ExecutionScheduler.@Nullable Admission admission) {
    final Mono<?> execution;
    try {
      execution = run.get();
    } catch (RuntimeException e) {
      // the slot was taken when it was asked for: a throw before the run is built (the
      // orchestrator validates its arguments) must not keep it for good
      if (admission != null) {
        admission.giveBack();
      }
      throw e;
    }
    final Disposable started =
        execution
            .doOnError(err ->
                log.atError()
                    .setCause(err)
                    .addKeyValue("executionId", executionId)
                    .log("Workflow execution failed"))
            .onErrorComplete()
            .doFinally(_ -> live.remove(executionId))
            .subscribe();
    live.put(executionId, started);
    if (started.isDisposed()) {
      live.remove(executionId); // ended before it was registered
    }
  }

  /** Cancels every run started here that is still going (shutdown, loss of leadership). */
  public void cancelAll() {
    live.values().forEach(Disposable::dispose);
    live.clear();
  }

  /**
   * Whether a run started here is still going.
   *
   * @param executionId the run
   * @return true while it runs
   */
  public boolean isLive(final String executionId) {
    return live.containsKey(executionId);
  }
}
