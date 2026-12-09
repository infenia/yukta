// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/** Tests for {@link ConditionalWrites}. */
class ConditionalWritesTest {

  private static final String TAG = "\"a\"";
  private static final String DONE = "done";

  private static Mono<String> write(final Mono<String> etag, final String... accepted) {
    return ConditionalWrites.run("k", etag, Mono.just(DONE))
        .contextWrite(c -> c.put(ConditionalWrites.CONTEXT_KEY, List.of(accepted)));
  }

  @Test
  void writesWithoutConditionOrWithOneThatHolds() {
    StepVerifier.create(write(Mono.never())).expectNext(DONE).verifyComplete();
    StepVerifier.create(write(Mono.just(TAG), "\"old\"", TAG)).expectNext(DONE).verifyComplete();
    StepVerifier.create(write(Mono.just(TAG), "*")).expectNext(DONE).verifyComplete();
  }

  @Test
  void refusesWriteOfSomethingElseThanWasRead() {
    StepVerifier.create(write(Mono.just(TAG), "\"old\""))
        .verifyError(PreconditionFailedException.class);
    StepVerifier.create(write(Mono.empty(), "*")).verifyError(PreconditionFailedException.class);
  }

  @Test
  void ofTwoWritersThatReadTheSameStateOneWins() {
    final AtomicReference<String> state = new AtomicReference<>(TAG);
    final Mono<Boolean> writer =
        ConditionalWrites.run(
                "two",
                Mono.fromSupplier(state::get),
                Mono.delay(java.time.Duration.ofMillis(20))
                    .doOnNext(_ -> state.set("\"b\""))
                    .thenReturn(true))
            .onErrorReturn(PreconditionFailedException.class, false)
            .contextWrite(c -> c.put(ConditionalWrites.CONTEXT_KEY, List.of(TAG)))
            .subscribeOn(Schedulers.parallel());

    StepVerifier.create(Flux.merge(writer, writer).collectList())
        .assertNext(won -> assertThat(won).containsExactlyInAnyOrder(true, false))
        .verifyComplete();
  }

  @Test
  @SuppressWarnings("PMD.UseConcurrentHashMap") // the order of the entries is the point
  void tagDependsOnContentNotOnMapOrder() {
    final Map<String, Integer> one = new LinkedHashMap<>();
    one.put("a", 1);
    one.put("b", 2);
    final Map<String, Integer> two = new LinkedHashMap<>();
    two.put("b", 2);
    two.put("a", 1);

    assertThat(ConditionalWrites.etag(one))
        .isEqualTo(ConditionalWrites.etag(two))
        .matches("\"[0-9a-f]{32}\"")
        .isNotEqualTo(ConditionalWrites.etag(Map.of("a", 1)));
  }
}
