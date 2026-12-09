// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.reply;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.service.reply.ReplyStarter.Started;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Tests for {@link ReplyStarter}. */
class ReplyStarterTest {

  private final InMemoryReplyRegistry replies = new InMemoryReplyRegistry();
  private final ReplyStarter starter = new ReplyStarter(replies, Duration.ofSeconds(2));

  private Mono<String> answering(final Map<String, Object> payload, final @Nullable Object answer) {
    replies.reply(String.valueOf(payload.get(InMemoryReplyRegistry.REPLY_TO_KEY)), answer);
    return Mono.just("e1");
  }

  @Test
  void withoutWaitTheRunIsOnlyStarted() {
    StepVerifier.create(starter.start(null, Map.of(), _ -> Mono.just("e1")))
        .expectNext(new Started("e1", false, null))
        .verifyComplete();
    StepVerifier.create(starter.start(0, Map.of(), _ -> Mono.just("e1")))
        .expectNext(new Started("e1", false, null))
        .verifyComplete();
  }

  @Test
  void replyInTimeComesBackEvenWhenItIsEmpty() {
    StepVerifier.create(starter.start(1, Map.of(), payload -> answering(payload, "ok")))
        .expectNext(new Started("e1", true, "ok"))
        .verifyComplete();
    StepVerifier.create(starter.start(1, Map.of(), payload -> answering(payload, null)))
        .expectNext(new Started("e1", true, null))
        .verifyComplete();
  }

  @Test
  void waitIsCappedAndClosed() {
    StepVerifier.withVirtualTime(() -> starter.start(600, Map.of(), _ -> Mono.just("e1")))
        .thenAwait(Duration.ofSeconds(2))
        .expectNext(new Started("e1", false, null))
        .verifyComplete();
    assertThat(replies.waiting()).isZero();
  }
}
