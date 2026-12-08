// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.service.ConditionalWrites;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

/** Tests for {@link IfMatchFilter}. */
class IfMatchFilterTest {

  private static List<String> seen(final MockServerHttpRequest request) {
    final AtomicReference<List<String>> seen = new AtomicReference<>();
    new IfMatchFilter()
        .filter(
            MockServerWebExchange.from(request),
            _ ->
                Mono.deferContextual(context -> {
                  seen.set(context.getOrDefault(ConditionalWrites.CONTEXT_KEY, List.of()));
                  return Mono.empty();
                }))
        .block();
    return seen.get();
  }

  @Test
  void tagsReachTheWrite_evenOnesThatCannotMatch() {
    assertThat(seen(MockServerHttpRequest.put("/x").header("If-Match", "\"a\", b").build()))
        .containsExactly("\"a\"", "b");
    assertThat(seen(MockServerHttpRequest.put("/x").header("If-Match", "").build()))
        .containsExactly("");
    assertThat(seen(MockServerHttpRequest.put("/x").build())).isEmpty();
  }
}
