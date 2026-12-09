// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.model.api.Page;
import java.time.Duration;
import java.util.List;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/** Tests for the behaviour described by {@link Pagination}. */
@NoArgsConstructor
@SuppressWarnings("PMD.TooManyMethods")
class SseStreamsAndPaginationTest {

  @Test
  void testEventsGetSequentialIds() {
    StepVerifier.create(
            SseStreams.events(
                Flux.just("a", "b"),
                null,
                Duration.ofSeconds(30),
                reactor.core.publisher.Mono.just(false)))
        .assertNext(e -> assertThat(e.id()).isEqualTo("0"))
        .assertNext(e -> assertThat(e.id()).isEqualTo("1"))
        .verifyComplete();
  }

  @Test
  void testLastEventIdSkipsAlreadyDeliveredEvents() {
    StepVerifier.create(
            SseStreams.events(
                Flux.just("a", "b", "c"),
                "1",
                Duration.ofSeconds(30),
                reactor.core.publisher.Mono.just(false)))
        .assertNext(e -> assertThat(e.data()).isEqualTo("c"))
        .verifyComplete();
  }

  @Test
  void testGarbageLastEventIdIsIgnored() {
    StepVerifier.create(
            SseStreams.events(
                Flux.just("a"),
                "not-a-number",
                Duration.ofSeconds(30),
                reactor.core.publisher.Mono.just(false)))
        .assertNext(e -> assertThat(e.data()).isEqualTo("a"))
        .verifyComplete();
  }

  @Test
  void testIdleStreamSendsKeepAliveComments() {
    final Flux<ServerSentEvent<String>> events =
        SseStreams.events(
            Flux.<String>never(),
            null,
            Duration.ofMillis(20),
            reactor.core.publisher.Mono.just(false));

    StepVerifier.create(events.take(2))
        .assertNext(e -> assertThat(e.comment()).isEqualTo("ping"))
        .assertNext(e -> assertThat(e.comment()).isEqualTo("ping"))
        .verifyComplete();
  }

  @Test
  void testKeepAliveStopsWhenDataEnds() {
    // Virtual time: no real timers, so a loaded CI runner cannot reorder the ticks and the end.
    StepVerifier.withVirtualTime(() ->
            SseStreams.events(
                Flux.just("a").delayElements(Duration.ofMillis(50)),
                null,
                Duration.ofMillis(10),
                reactor.core.publisher.Mono.just(false)))
        .thenAwait(Duration.ofMillis(200))
        .thenConsumeWhile(e -> true)
        .verifyComplete();
  }

  @Test
  void pagesFollowTheCursorToTheEnd() {
    final List<String> all = List.of("a", "b", "c");

    final Page<String> first = Pagination.page(all, 2, null, id -> id);
    final Page<String> last = Pagination.page(all, 2, first.nextCursor(), id -> id);

    assertThat(first.items()).containsExactly("a", "b");
    assertThat(first.total()).isEqualTo(3);
    assertThat(last.items()).containsExactly("c");
    assertThat(last.nextCursor()).isNull();
  }

  @Test
  void cursorWhoseItemLeftTheListSkipsNothing() {
    final String cursor =
        Pagination.page(List.of("a", "b", "c", "d"), 2, null, i -> i).nextCursor();

    assertThat(Pagination.page(List.of("a", "c", "d"), 2, cursor, i -> i).items())
        .containsExactly("c", "d");
    assertThat(Pagination.page(List.<String>of(), 2, cursor, i -> i).items()).isEmpty();
  }

  @Test
  void sizeHasDefaultAndMaximum() {
    assertThat(Pagination.size(null)).isEqualTo(500);
    assertThat(Pagination.size(0)).isEqualTo(500);
    assertThat(Pagination.size(7)).isEqualTo(7);
    assertThat(Pagination.size(99_999)).isEqualTo(1_000);
  }

  @ParameterizedTest
  @ValueSource(strings = {"?", "nope", "zzz"})
  void cursorThatWasNotGivenOutIsRefused(final String cursor) {
    assertThatThrownBy(() -> Pagination.page(List.of("a", "b"), 5, cursor, id -> id))
        .isInstanceOf(ServerWebInputException.class)
        .hasMessageContaining("Unknown cursor");
  }

  @Test
  void finishedRunEndsItsStreamWithEndEvent() {
    StepVerifier.create(
            SseStreams.events(
                Flux.just("a"),
                null,
                Duration.ofMinutes(1),
                reactor.core.publisher.Mono.just(true)))
        .expectNextMatches(event -> "0".equals(event.id()) && event.event() == null)
        .expectNextMatches(
            event -> SseStreams.END.equals(event.event()) && "{}".equals(event.data()))
        .verifyComplete();
  }

  @Test
  void anIdWithAnEpochCountsOnlyWithinThatEpoch() {
    assertThat(SseStreams.sequence("e-1", "e-1-7")).isEqualTo(7);
    assertThat(SseStreams.sequence("e-1", "e-2-7")).isEqualTo(-1);
    assertThat(SseStreams.sequence("e", "7")).isEqualTo(-1);
    assertThat(SseStreams.sequence("e", "e-x")).isEqualTo(-1);
  }
}
