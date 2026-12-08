// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.filter;

import com.infenia.yukta.model.api.Problem;
import java.util.List;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/** Ends a request in a filter with a {@link Problem}. */
@UtilityClass
class Problems {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /* default */ static Mono<Void> reject(
      final ServerWebExchange exchange, final HttpStatus status, final String detail) {
    return reject(exchange, status, null, detail);
  }

  /* default */ static Mono<Void> reject(
      final ServerWebExchange exchange,
      final HttpStatus status,
      @Nullable final String code,
      final String detail) {
    final ServerHttpResponse response = exchange.getResponse();
    response.setStatusCode(status);
    response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
    final String path = exchange.getRequest().getPath().value();
    final byte[] body = JSON.writeValueAsBytes(Problem.of(status, code, detail, path, List.of()));
    return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
  }
}
