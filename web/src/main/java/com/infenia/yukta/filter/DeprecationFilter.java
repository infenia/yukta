// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.filter;

import com.infenia.yukta.docs.ApiDeprecated;
import com.infenia.yukta.docs.DeprecatedOperations;
import com.infenia.yukta.service.metrics.ApiRequestMetrics;
import java.time.format.DateTimeFormatter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.HandlerMapping;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import reactor.core.publisher.Mono;

/**
 * Tells clients that they called an {@link ApiDeprecated} endpoint: {@code Deprecation}, {@code
 * Sunset} and {@code Link rel="successor-version"} headers, and one count in {@code
 * yukta.api.deprecated{route}} so removal can follow real use. The handler is known only once the
 * request is mapped, so the headers are added just before the response is committed.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 21)
public class DeprecationFilter implements WebFilter {

  private final ApiRequestMetrics metrics;

  /**
   * Creates the filter.
   *
   * @param metrics where calls are counted
   */
  public DeprecationFilter(final ApiRequestMetrics metrics) {
    this.metrics = metrics;
  }

  @Override
  public Mono<Void> filter(final ServerWebExchange exchange, final WebFilterChain chain) {
    exchange
        .getResponse()
        .beforeCommit(() -> {
          mark(exchange);
          return Mono.empty();
        });
    return chain.filter(exchange);
  }

  private void mark(final ServerWebExchange exchange) {
    final ApiDeprecated deprecated =
        DeprecatedOperations.deprecation(
            exchange.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE));
    if (deprecated == null) {
      return;
    }
    final ApiDeprecated.Dates dates = ApiDeprecated.Dates.of(deprecated);
    final HttpHeaders headers = exchange.getResponse().getHeaders();
    headers.set("Deprecation", "@" + dates.since().toEpochSecond());
    headers.set("Sunset", DateTimeFormatter.RFC_1123_DATE_TIME.format(dates.sunset()));
    if (!deprecated.replacement().isEmpty()) {
      headers.add(
          HttpHeaders.LINK, "<" + deprecated.replacement() + ">; rel=\"successor-version\"");
    }
    final PathPattern route = exchange.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
    metrics.deprecatedCall(route == null ? "unknown" : route.getPatternString());
  }
}
