// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service;

import com.infenia.yukta.util.CommandSequencer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;
import reactor.core.publisher.Mono;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes that a caller can make depend on what it read: the write runs only while the resource
 * still has one of the entity tags in the Reactor context. Writes of one resource run one after the
 * other, so two callers that read the same state cannot both win.
 *
 * <p>ponytail: the order holds within one server; with several writing servers it needs a
 * compare-and-set in the store.
 */
@UtilityClass
public class ConditionalWrites {

  /** Reactor context key of the accepted entity tags, a {@code List<String>}. */
  public static final String CONTEXT_KEY = "yukta.if-match";

  private static final String ANY = "*";

  private static final CommandSequencer SEQUENCE = new CommandSequencer();

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

  /**
   * Runs a write in its turn, if the resource still is what the caller read.
   *
   * @param <T> what the write returns
   * @param key the resource whose writes run one after the other
   * @param etag the entity tag of the resource now; empty when there is none
   * @param write the write
   * @return its result; errors with {@link PreconditionFailedException}
   */
  public static <T> Mono<T> run(final Object key, final Mono<String> etag, final Mono<T> write) {
    return SEQUENCE.sequence(
        key,
        Mono.deferContextual(context -> {
          final List<String> accepted =
              context.<List<String>>getOrEmpty(CONTEXT_KEY).orElse(List.of());
          return accepted.isEmpty()
              ? write
              : etag.filter(now -> accepted.contains(ANY) || accepted.contains(now))
                  .switchIfEmpty(Mono.error(PreconditionFailedException::new))
                  .flatMap(_ -> write);
        }));
  }

  /**
   * The entity tag of a resource: the same for the same content, whatever the order of its maps.
   *
   * @param content the resource, without secrets (a tag must not help to guess one)
   * @return the quoted tag
   */
  @SneakyThrows
  public static String etag(final Object content) {
    final byte[] json = JSON.writeValueAsString(content).getBytes(StandardCharsets.UTF_8);
    final byte[] hash = MessageDigest.getInstance("SHA-256").digest(json);
    return '"' + HexFormat.of().formatHex(hash, 0, 16) + '"';
  }
}
