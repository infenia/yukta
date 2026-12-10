// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator;

import io.micrometer.core.instrument.Metrics;
import java.time.Duration;
import reactor.core.publisher.BufferOverflowStrategy;
import reactor.util.retry.Retry;
import com.infenia.yukta.logging.api.PluginLogStore;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/**
 * Non-blocking subscriber to log events from TaskTrackerService.
 *
 * <p>Subscribes once to the tracker's log sink at startup and writes each log entry to the
 * PluginLogStore asynchronously on boundedElastic scheduler. Designed to be transparent to
 * execution flow — writes happen in parallel, never blocking the main execution threads.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class LogStoreSubscriber {

  /** Lines held while the store is slower than the feed. */
  private static final int BUFFER = 10_000;


  /** The log storage backend. */
  private final PluginLogStore store;

  /** The source of log events. */
  private final TaskTrackerService taskTracker;

  /** The subscription to the log event stream. */
  private Disposable subscription;

  /**
   * Initialize and subscribe to the log sink.
   *
   * <p>Called automatically by Spring after construction. Subscribes to task tracker's log events
   * and writes them to the store.
   */
  @PostConstruct
  public void init() {
    subscription = buildAndSubscribe();
    log.info("Log store subscriber initialized");
  }

  /**
   * Build and subscribe to the log pipeline. Extracted for testability.
   *
   * @return the Disposable subscription
   */
  protected Disposable buildAndSubscribe() {
    return buildLogPipeline()
        // the feed outlives any one error: subscribe again after a pause
        .retryWhen(
            Retry.backoff(Long.MAX_VALUE, Duration.ofSeconds(1)).maxBackoff(Duration.ofSeconds(30)))
        .subscribe(
            null,
            error -> log.error("Log store subscription failed", error),
            () -> log.info("Log store subscription completed"));
  }

  /**
   * Build the reactive pipeline for log processing. Extracted for testability.
   *
   * @return the Flux representing the log processing pipeline
   */
  protected Flux<Void> buildLogPipeline() {
    return taskTracker
        .getLogFlux()
        // in order: lines of one run must be stored as written (flatMap ran the writes at once,
        // each on a worker of its own). The writes are short; the hot feed is moved off its thread.
        // a burst beyond the buffer drops the oldest lines and counts them, never silently
        .onBackpressureBuffer(
            BUFFER,
            _ -> Metrics.counter("yukta.log.store.dropped").increment(),
            BufferOverflowStrategy.DROP_OLDEST)
        .publishOn(Schedulers.boundedElastic())
        .concatMap(entry ->
            store
                .write(entry)
                .onErrorResume(error -> {
                  log.atWarn()
                      .addKeyValue("executionId", entry.executionId())
                      .addKeyValue("error", error.getMessage())
                      .log("Failed to write log entry");
                  return reactor.core.publisher.Mono.empty();
                }))
        .subscribeOn(Schedulers.boundedElastic());
  }

  /** Dispose of the subscription when component is destroyed. */
  @PreDestroy
  public void dispose() {
    if (subscription != null && !subscription.isDisposed()) {
      subscription.dispose();
      log.info("Log store subscriber disposed");
    }
  }
}
