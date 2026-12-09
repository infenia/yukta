// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.filter;

import com.infenia.yukta.service.ConditionalWrites;
import java.util.Arrays;
import java.util.List;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/** Hands the entity tags of {@code If-Match} to the writes that check them. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 6)
public class IfMatchFilter implements WebFilter {

  @Override
  public Mono<Void> filter(final ServerWebExchange exchange, final WebFilterChain chain) {
    final List<String> sent = exchange.getRequest().getHeaders().get(HttpHeaders.IF_MATCH);
    if (sent == null) {
      return chain.filter(exchange);
    }
    // split here: getIfMatch() drops what it cannot parse, and a write whose only tag was dropped
    // would go through unchecked
    final List<String> accepted =
        Arrays.stream(String.join(",", sent).split(",", -1)).map(String::strip).toList();
    return chain
        .filter(exchange)
        .contextWrite(context -> context.put(ConditionalWrites.CONTEXT_KEY, accepted));
  }
}
