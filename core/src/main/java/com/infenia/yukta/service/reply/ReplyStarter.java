// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.reply;

import com.infenia.yukta.plugin.gateway.ReplyGateway;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;

/** Starts a run and, if asked, waits for the answer of its {@code REPLY} terminal. */
public class ReplyStarter {

  /** The open waits. */
  private final InMemoryReplyRegistry replies;

  /** Longest a call may wait. */
  private final Duration maxWait;

  /**
   * Creates the starter.
   *
   * @param replies the open waits
   * @param maxWait the longest a call may wait
   */
  public ReplyStarter(final InMemoryReplyRegistry replies, final Duration maxWait) {
    this.replies = replies;
    this.maxWait = maxWait;
  }

  /**
   * A started run.
   *
   * @param executionId the run
   * @param replied whether its reply came in time
   * @param reply the reply; may be null when {@code replied}
   */
  public record Started(String executionId, boolean replied, @Nullable Object reply) {}

  /**
   * Starts the run.
   *
   * @param waitSeconds how long to wait for the reply; null or 0 does not wait
   * @param payload the start payload
   * @param starter starts the run with a payload and gives its execution id
   * @return the run, with its reply when one came in time
   */
  public Mono<Started> start(
      @Nullable final Integer waitSeconds,
      final Map<String, Object> payload,
      final Function<Map<String, Object>, Mono<String>> starter) {
    if (waitSeconds == null || waitSeconds <= 0) {
      return starter.apply(payload).map(id -> new Started(id, false, null));
    }
    final Duration wait =
        Duration.ofSeconds(waitSeconds).compareTo(maxWait) < 0
            ? Duration.ofSeconds(waitSeconds)
            : maxWait;
    final String key = UUID.randomUUID().toString();
    final Mono<Object> reply = replies.open(key);
    // a HashMap: a start payload may hold null values, which ConcurrentHashMap refuses
    @SuppressWarnings("PMD.UseConcurrentHashMap")
    final Map<String, Object> keyed = new HashMap<>(payload);
    keyed.put(ReplyGateway.REPLY_TO_KEY, key);
    return starter
        .apply(keyed)
        .flatMap(id ->
            reply
                .map(answer -> new Started(id, true, answer))
                .switchIfEmpty(Mono.fromSupplier(() -> new Started(id, true, null)))
                .timeout(wait, Mono.fromSupplier(() -> new Started(id, false, null))))
        .doFinally(_ -> replies.close(key));
  }
}
