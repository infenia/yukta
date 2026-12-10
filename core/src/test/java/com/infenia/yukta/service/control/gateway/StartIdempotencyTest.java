// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.infenia.yukta.service.log.ExecutionLogEvent;
import com.infenia.yukta.service.log.InMemoryExecutionLogStore;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import com.infenia.yukta.testsupport.YuktaSettings;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@NoArgsConstructor
@SuppressWarnings({"PMD.AvoidDuplicateLiterals", "PMD.TooManyMethods"})
class StartIdempotencyTest {

  private final AtomicLong nanos = new AtomicLong();
  private final StartIdempotency idempotency =
      StartIdempotencyFixture.create(Duration.ofMinutes(10), nanos::get);
  private final AtomicInteger starts = new AtomicInteger();

  private Mono<String> start() {
    return Mono.fromSupplier(() -> "exec-" + starts.incrementAndGet());
  }

  @Test
  void settingsBuildRegistryThatStartsKeyOnce() {
    final StartIdempotency fromSettings =
        StartIdempotencyFixture.create(
            YuktaSettings.bind(Map.of("yukta.start.idempotency-ttl", "1m")),
            new InMemoryExecutionLogStore());

    StepVerifier.create(fromSettings.once("s/w", "k1", this::start))
        .expectNext("exec-1")
        .verifyComplete();
    assertThat(starts.get()).isEqualTo(1);
  }

  @Test
  void rememberedExecutionThatIsNoLongerReusableIsReplacedByFreshStart() {
    StepVerifier.create(idempotency.once("s/w", "k2", this::start))
        .expectNext("exec-1")
        .verifyComplete();

    StepVerifier.create(idempotency.once("s/w", "k2", this::start, id -> false))
        .expectNext("exec-2")
        .verifyComplete();
    assertThat(starts.get()).isEqualTo(2);
  }

  @Test
  void sameKey_returnsTheFirstExecution_andStartsOnlyOnce() {
    StepVerifier.create(idempotency.once("s/w", "k1", this::start))
        .expectNext("exec-1")
        .verifyComplete();
    StepVerifier.create(idempotency.once("s/w", "k1", this::start))
        .expectNext("exec-1")
        .verifyComplete();

    assertThat(starts).hasValue(1);
  }

  @Test
  void differentKeysAndScopes_startSeparately() {
    idempotency.once("s/w", "k1", this::start).block();
    idempotency.once("s/w", "k2", this::start).block();
    idempotency.once("s/other", "k1", this::start).block();

    assertThat(starts).hasValue(3);
  }

  @Test
  void noKey_neverDeduplicates() {
    idempotency.once("s/w", null, this::start).block();
    idempotency.once("s/w", "  ", this::start).block();
    idempotency.once("s/w", null, this::start).block();

    assertThat(starts).hasValue(3);
  }

  @Test
  void afterTheWindow_theKeyIsForgotten() {
    idempotency.once("s/w", "k1", this::start).block();

    nanos.addAndGet(Duration.ofMinutes(11).toNanos());

    StepVerifier.create(idempotency.once("s/w", "k1", this::start))
        .expectNext("exec-2")
        .verifyComplete();
  }

  @Test
  void failedStart_isNotRemembered_soTheRetryRunsAgain() {
    final AtomicInteger calls = new AtomicInteger();

    StepVerifier.create(
            idempotency.once(
                "s/w",
                "k1",
                () ->
                    Mono.defer(() ->
                        Mono.<String>error(
                            new IllegalStateException("x" + calls.incrementAndGet())))))
        .expectError(IllegalStateException.class)
        .verify();
    StepVerifier.create(idempotency.once("s/w", "k1", this::start))
        .expectNext("exec-1")
        .verifyComplete();

    assertThat(calls).hasValue(1);
  }

  @Test
  void defaultConstructor_usesTheSystemClock() {
    final StartIdempotency real = StartIdempotencyFixture.create(Duration.ofMinutes(1));

    assertThat(real.once("s/w", "k", () -> Mono.just("a")).block()).isEqualTo("a");
    assertThat(real.once("s/w", "k", () -> Mono.just("b")).block()).isEqualTo("a");
  }

  @Test
  void keys_surviveRestart_whenLogIsKept() {
    final InMemoryExecutionLogStore log = new InMemoryExecutionLogStore();
    final StartIdempotency before = StartIdempotencyFixture.create(Duration.ofMinutes(10), log);
    before.reload().block();
    assertThat(before.once("s/w", "k1", this::start).block()).isEqualTo("exec-1");

    final StartIdempotency after = StartIdempotencyFixture.create(Duration.ofMinutes(10), log);
    after.reload().block();

    assertThat(after.once("s/w", "k1", this::start).block()).isEqualTo("exec-1");
    assertThat(after.once("s/w", "k2", this::start).block()).isEqualTo("exec-2");
    assertThat(starts).hasValue(2);
  }

  @Test
  void keyReusedWithDifferentRequest_isConflict_alsoAfterRestart() {
    final InMemoryExecutionLogStore log = new InMemoryExecutionLogStore();
    final StartIdempotency before = StartIdempotencyFixture.create(Duration.ofMinutes(10), log);
    assertThat(before.once("s/w", "k1", "aa", this::start).block()).isEqualTo("exec-1");
    assertThat(before.once("s/w", "k1", "aa", this::start).block()).isEqualTo("exec-1");
    StepVerifier.create(before.once("s/w", "k1", "bb", this::start))
        .expectError(com.infenia.yukta.service.ConflictException.class)
        .verify();

    final StartIdempotency after = StartIdempotencyFixture.create(Duration.ofMinutes(10), log);
    after.reload().block();

    StepVerifier.create(after.once("s/w", "k1", "bb", this::start))
        .expectError(com.infenia.yukta.service.ConflictException.class)
        .verify();
    assertThat(starts).hasValue(1);
  }

  @Test
  void overlongKey_isRefused() {
    StepVerifier.create(
            idempotency.once(
                "s/w", "k".repeat(StartIdempotency.MAX_KEY_LENGTH + 1), this::start))
        .expectError(IllegalArgumentException.class)
        .verify();
    assertThat(starts).hasValue(0);
  }

  @Test
  void expiredKeys_areNotReloaded_andFailedStartIsNotLogged() {
    final InMemoryExecutionLogStore log = new InMemoryExecutionLogStore();
    final StartIdempotency first = StartIdempotencyFixture.create(Duration.ofMinutes(10), log);
    first
        .once("s/w", "failed", () -> Mono.<String>error(new IllegalStateException("no")))
        .onErrorResume(e -> Mono.empty())
        .block();
    first.once("s/w", "old", this::start).block();

    final StartIdempotency tiny = StartIdempotencyFixture.create(Duration.ofNanos(1), log);
    tiny.reload().block();
    final StartIdempotency normal = StartIdempotencyFixture.create(Duration.ofMinutes(10), log);
    normal.reload().block();

    assertThat(log.readAll().collectList().block()).hasSize(1);
    assertThat(tiny.once("s/w", "old", this::start).block()).isEqualTo("exec-2");
    assertThat(normal.once("s/w", "failed", this::start).block()).isEqualTo("exec-3");
  }

  @Test
  @ExpectedErrorLog("ERROR com.infenia.yukta.service.control.gateway.StartIdempotency - ")
  void reloadThatFails_isLoggedAndStartsStillWork() {
    final InMemoryExecutionLogStore unreadable =
        new InMemoryExecutionLogStore() {
          @Override
          public reactor.core.publisher.Flux<ExecutionLogEvent> ofType(
              final ExecutionLogEvent.Type type, final java.time.Instant since) {
            return reactor.core.publisher.Flux.error(new IllegalStateException("unreadable"));
          }
        };
    final StartIdempotency broken =
        StartIdempotencyFixture.create(Duration.ofMinutes(10), unreadable);

    broken.afterSingletonsInstantiated();

    assertThat(broken.once("s/w", "k", this::start).block()).isEqualTo("exec-1");
  }

  @Test
  void withoutLog_reloadingDoesNothing() {
    final StartIdempotency idle = StartIdempotencyFixture.create(Duration.ofMinutes(1));
    idle.reload().block();

    assertThat(idle.once("s/w", "k", this::start).block()).isEqualTo("exec-1");
  }

  @Test
  void otherLogEvents_areIgnoredWhenReloading() {
    final InMemoryExecutionLogStore log = new InMemoryExecutionLogStore();
    log.append(ExecutionLogEvent.started("e", "s", "w", "v", Map.of()));
    final StartIdempotency reloaded = StartIdempotencyFixture.create(Duration.ofMinutes(10), log);
    reloaded.reload().block();

    assertThat(reloaded.once("s/w", "k", this::start).block()).isEqualTo("exec-1");
  }

  @Test
  void pastTheKeyLimit_anEvictedKeyStartsAgain() {
    final StartIdempotency capped =
        new StartIdempotency(
            Duration.ofMinutes(10), nanos::get, new InMemoryExecutionLogStore(), 2);
    for (int i = 0; i < 50; i++) {
      capped.once("s/w", "k" + i, this::start).block();
    }
    for (int i = 0; i < 50; i++) {
      capped.once("s/w", "k" + i, this::start).block();
    }

    // only a few keys fit, so most repeats start again (documented ceiling)
    assertThat(starts.get()).isGreaterThan(60);
  }

  @Test
  void springConstructor_readsTheLimitsFromConfiguration() {
    final StartIdempotency configured =
        StartIdempotencyFixture.create(Duration.ofMinutes(1), new InMemoryExecutionLogStore(), 10);

    configured.once("s/w", "k", this::start).block();
    configured.once("s/w", "k", this::start).block();

    assertThat(starts).hasValue(1);
  }

  @Test
  void inputEntriesInTheLogAreNotTakenForIdempotencyKeys() {
    final InMemoryExecutionLogStore log = new InMemoryExecutionLogStore();
    log.append(ExecutionLogEvent.idempotencyKey("exec-0", "s/w\0k1"));
    log.append(
        ExecutionLogEvent.input(
            "exec-0", "s", "w", "n", Map.of("event", "INPUT_REQUESTED", "requestId", "q1")));
    final StartIdempotency reloaded = StartIdempotencyFixture.create(Duration.ofMinutes(10), log);

    assertThatCode(reloaded::afterSingletonsInstantiated).doesNotThrowAnyException();
    assertThat(starts.get()).isZero();
  }

  @Test
  void reload_holdsStartsBackUntilTheKeysAreLoaded() throws InterruptedException {
    final java.util.concurrent.CountDownLatch reading = new java.util.concurrent.CountDownLatch(1);
    final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
    final InMemoryExecutionLogStore slowLog =
        new InMemoryExecutionLogStore() {
          @Override
          public reactor.core.publisher.Flux<ExecutionLogEvent> ofType(
              final ExecutionLogEvent.Type type, final java.time.Instant since) {
            return reactor.core.publisher.Flux.defer(
                    () -> {
                      reading.countDown();
                      try {
                        go.await();
                      } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                      }
                      return super.ofType(type, since);
                    })
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
          }
        };
    final com.infenia.yukta.service.runtime.ExecutionScheduler scheduler =
        new com.infenia.yukta.service.runtime.ExecutionScheduler(YuktaSettings.bind(Map.of()));
    final StartIdempotency idempotency =
        StartIdempotencyFixture.create(Duration.ofMinutes(10), slowLog);
    idempotency.setExecutionScheduler(scheduler);

    final var done = idempotency.reload().toFuture();
    assertThat(reading.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    assertThat(scheduler.acquire("s", "w", 0, null).refused()).isTrue();
    go.countDown();
    done.join();

    // The hold is released in doFinally, which may run just after the reload completes.
    org.awaitility.Awaitility.await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(scheduler.acquire("s", "w", 0, null).refused()).isFalse());
  }
}
