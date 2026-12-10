// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.gateway;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.infenia.yukta.config.YuktaProperties;
import com.infenia.yukta.service.log.ExecutionLogEvent;
import com.infenia.yukta.service.log.ExecutionLogStore;
import com.infenia.yukta.service.runtime.ExecutionScheduler;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Predicate;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;

/**
 * Makes workflow starts safe to retry.
 *
 * <p>A client that repeats a start with the same idempotency key within the time window gets the
 * execution id of the first start instead of a second execution. A start that failed is forgotten,
 * so retrying it runs again.
 */
@Component
@Slf4j
public class StartIdempotency implements SmartInitializingSingleton {

  /** Execution id by scope and key; entries expire a fixed time after they were written. */
  private final Cache<String, Mono<String>> entries;

  /** Where keys are written and read back after a restart. */
  private final ExecutionLogStore logStore;

  /** Holds back new runs while the keys load; null when there is no scheduler. */
  private ExecutionScheduler scheduler;

  /** How long a key remembers its execution. */
  private final Duration ttl;

  /** What each key's first request carried, to refuse the key on a different request. */
  private final Cache<String, String> fingerprints;

  /** The longest key accepted. */
  /* default */ static final int MAX_KEY_LENGTH = 255;

  /** How long the reload may hold starts back. */
  private static final Duration RELOAD_TIMEOUT = Duration.ofSeconds(30);

  /** Where the fingerprint is kept in the log event. */
  private static final String FINGERPRINT = "fingerprint";

  /**
   * Creates the registry.
   *
   * @param properties the {@code yukta.start} settings: key lifetime and most keys remembered
   * @param log the execution log, which keeps keys across a restart when it is on disk
   */
  @Autowired
  public StartIdempotency(final YuktaProperties properties, final ExecutionLogStore log) {
    this(
        properties.start().idempotencyTtl(),
        Ticker.systemTicker(),
        log,
        properties.start().idempotencyMaxKeys());
  }

  /* default */ StartIdempotency(
      final Duration ttl, final Ticker ticker, final ExecutionLogStore log, final long maxKeys) {
    this.ttl = ttl;
    this.logStore = log;
    this.entries =
        Caffeine.newBuilder()
            .expireAfterWrite(ttl)
            .maximumSize(Math.max(1, maxKeys))
            .executor(Runnable::run)
            .ticker(ticker)
            .build();
    this.fingerprints =
        Caffeine.newBuilder()
            .expireAfterWrite(ttl)
            .maximumSize(Math.max(1, maxKeys))
            .executor(Runnable::run)
            .ticker(ticker)
            .build();
  }

  /** Reloads the keys written before the last restart that have not expired yet. */
  @Override
  public void afterSingletonsInstantiated() {
    reload()
        .onErrorResume(error -> {
          log.atError().setCause(error).log("Could not reload the idempotency keys");
          return Mono.empty();
        })
        .subscribe();
  }

  /**
   * Reads the stored keys; no run is admitted until it is done ({@link
   * ExecutionScheduler#holdStarts()}), or a repeated start could slip past a key from before the
   * restart.
   *
   * @return completes when the keys are loaded
   */
  /* default */ Mono<Void> reload() {
    return Mono.defer(() -> {
      final ExecutionScheduler gate = scheduler;
      final Runnable release = gate == null ? () -> {} : gate.holdStarts();
      final Instant oldest = Instant.now().minus(ttl);
      return logStore
          .ofType(ExecutionLogEvent.Type.IDEMPOTENCY_KEY, oldest)
          .doOnNext(event -> {
            entries.put(event.status(), Mono.just(event.executionId()));
            final String fingerprint = event.nodeStatuses().get(FINGERPRINT);
            if (fingerprint != null) {
              fingerprints.put(event.status(), fingerprint);
            }
          })
          .then()
          .timeout(RELOAD_TIMEOUT)
          .doFinally(_ -> release.run());
    });
  }

  /**
   * Lets the reload hold back new runs while it works.
   *
   * @param executionScheduler the scheduler
   */
  @Autowired(required = false)
  public void setExecutionScheduler(final ExecutionScheduler executionScheduler) {
    this.scheduler = executionScheduler;
  }

  /**
   * Starts once per key.
   *
   * @param scope what the key is unique within (session and workflow)
   * @param key the client's idempotency key, or null/blank for none
   * @param start starts a new execution and returns its id
   * @return the execution id of the first start with this key within the TTL
   */
  public Mono<String> once(
      final String scope, final String key, final Supplier<Mono<String>> start) {
    return once(scope, key, null, start, _ -> true);
  }

  /**
   * Starts once per key, and refuses the key when it comes back with a different request.
   *
   * @param scope what the key is unique within (session and workflow)
   * @param key the client's idempotency key, or null/blank for none
   * @param fingerprint what identifies the request, such as a hash of its payload, or null to not
   *     compare
   * @param start starts a new execution and returns its id
   * @return the execution id of the first start with this key within the TTL; fails with {@link
   *     com.infenia.yukta.service.ConflictException} when the first request was a different one
   */
  public Mono<String> once(
      final String scope,
      final String key,
      @Nullable final String fingerprint,
      final Supplier<Mono<String>> start) {
    return once(scope, key, fingerprint, start, _ -> true);
  }

  /**
   * Starts once per key while the remembered execution is still wanted.
   *
   * @param scope what the key is unique within (session and workflow)
   * @param key the client's idempotency key, or null/blank for none
   * @param start starts a new execution and returns its id
   * @param reusable whether the remembered execution still counts as the answer; when it does not
   *     (for example the restarted run already finished), the key starts a fresh execution
   * @return the remembered execution id, or the id of a new start
   */
  public Mono<String> once(
      final String scope,
      final String key,
      final Supplier<Mono<String>> start,
      final Predicate<String> reusable) {
    return once(scope, key, null, start, reusable);
  }

  private Mono<String> once(
      final String scope,
      final String key,
      @Nullable final String fingerprint,
      final Supplier<Mono<String>> start,
      final Predicate<String> reusable) {
    if (key == null || key.isBlank()) {
      return start.get();
    }
    if (key.length() > MAX_KEY_LENGTH) {
      return Mono.error(
          new IllegalArgumentException(
              "Idempotency-Key is longer than " + MAX_KEY_LENGTH + " characters"));
    }
    final String mapKey = scope + "\0" + key;
    final String first = fingerprints.getIfPresent(mapKey);
    if (fingerprint != null && first != null && !first.equals(fingerprint)) {
      return Mono.error(
          new com.infenia.yukta.service.ConflictException(
              "Idempotency-Key reused with a different payload"));
    }
    final Mono<String> remembered = entries.getIfPresent(mapKey);
    if (remembered != null) {
      // Only a remembered id is vetted; the run this call starts is not registered yet.
      return remembered
          .flatMap(id -> {
            if (reusable.test(id)) {
              return Mono.just(id);
            }
            entries.asMap().remove(mapKey, remembered);
            return once(scope, key, fingerprint, start, reusable);
          })
          .doOnError(_ -> entries.asMap().remove(mapKey, remembered));
    }
    final Mono<String> result =
        entries.get(
            mapKey,
            _ ->
                start
                    .get()
                    .doOnNext(executionId -> {
                      if (fingerprint != null) {
                        fingerprints.put(mapKey, fingerprint);
                      }
                      logStore.append(
                          ExecutionLogEvent.idempotencyKey(executionId, mapKey, fingerprint));
                    })
                    .cache());
    // A failed start is not remembered, so the client can retry with the same key.
    return result.doOnError(_ -> entries.asMap().remove(mapKey, result));
  }
}
