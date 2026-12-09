// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.filter;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.infenia.yukta.config.YuktaProperties;
import com.infenia.yukta.plugin.control.ControlActor;
import com.infenia.yukta.security.RequestPaths;
import java.net.URI;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Answers a POST that repeats an {@code Idempotency-Key} with the answer of the first one, so a
 * client that lost the answer can send the request again. The key counts per caller and URL for
 * {@code yukta.start.idempotency-ttl}; only a successful answer is kept.
 *
 * <p>Starting a run has its own, durable rule ({@code StartIdempotency}).
 *
 * <p>ponytail: answers live in memory, so a restart forgets them, and a request whose connection
 * drops while it still runs is forgotten too; store them next to the start keys if that hurts.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class IdempotencyFilter implements WebFilter {

  /** The request header. */
  public static final String HEADER = "Idempotency-Key";

  private static final int MAX_KEY = 255;

  /** The most memory the kept answers take. */
  private static final long MAX_BYTES = 32L * 1024 * 1024;

  /** What a kept answer weighs besides its body. */
  private static final int OVERHEAD = 512;

  /**
   * The POSTs this is for: not a start (see above), the model relay and MCP (streams), nor the
   * token answer (no caller to keep it for, and its token works once anyway).
   */
  private static final Pattern COVERED =
      Pattern.compile(
          "/api/(?!v1/sessions/[^/]+/workflows/[^/]+/executions$|v1/assistant/|agent/v1/mcp$"
              + "|v1/inputs/token-answer$).*");

  private final Cache<String, Answer> answers;

  /**
   * Creates the filter.
   *
   * @param properties says how long a key is remembered
   */
  public IdempotencyFilter(final YuktaProperties properties) {
    this.answers =
        Caffeine.newBuilder()
            .expireAfterWrite(properties.start().idempotencyTtl())
            .maximumWeight(MAX_BYTES)
            .weigher((String id, Answer answer) -> OVERHEAD + id.length() + answer.body().length)
            .build();
  }

  /** A kept answer; one without a status marks a request that still runs. */
  private record Answer(@Nullable HttpStatusCode status, @Nullable MediaType type, byte[] body) {}

  @Override
  public Mono<Void> filter(final ServerWebExchange exchange, final WebFilterChain chain) {
    final String key = exchange.getRequest().getHeaders().getFirst(HEADER);
    if (key == null
        || key.isBlank()
        || !HttpMethod.POST.equals(exchange.getRequest().getMethod())
        || !COVERED
            .matcher(RequestPaths.normalized(exchange.getRequest().getPath().value()))
            .matches()) {
      return chain.filter(exchange);
    }
    if (key.length() > MAX_KEY) {
      return Problems.reject(
          exchange, HttpStatus.BAD_REQUEST, HEADER + " must be at most " + MAX_KEY + " characters");
    }
    final URI uri = exchange.getRequest().getURI();
    return Mono.deferContextual(context ->
        once(
            exchange,
            chain,
            String.join(
                "\0",
                context.getOrDefault(ControlActor.CONTEXT_KEY, ""),
                uri.getRawPath(),
                String.valueOf(uri.getRawQuery()),
                key)));
  }

  private Mono<Void> once(
      final ServerWebExchange exchange, final WebFilterChain chain, final String id) {
    final Answer running = new Answer(null, null, new byte[0]);
    final Answer known = answers.asMap().putIfAbsent(id, running);
    if (known == null) {
      final ServerHttpResponse recorder =
          new Recorder(
              exchange.getResponse(),
              (type, body) ->
                  answers.put(id, new Answer(status(exchange.getResponse()), type, body)));
      return chain
          .filter(exchange.mutate().response(recorder).build())
          // a no-op once the answer took the marker's place
          .doFinally(_ -> answers.asMap().remove(id, running));
    }
    if (known.status() == null) {
      return Problems.reject(
          exchange,
          HttpStatus.CONFLICT,
          "IDEMPOTENCY_IN_PROGRESS",
          "The first request with this " + HEADER + " is still running");
    }
    final ServerHttpResponse response = exchange.getResponse();
    response.setStatusCode(known.status());
    response.getHeaders().setContentType(known.type());
    return response.writeWith(Mono.just(response.bufferFactory().wrap(known.body())));
  }

  private static HttpStatusCode status(final ServerHttpResponse response) {
    final HttpStatusCode status = response.getStatusCode();
    return status == null ? HttpStatus.OK : status;
  }

  /** Keeps a successful answer before it is sent, as the client may never get it. */
  private static final class Recorder extends ServerHttpResponseDecorator {

    private final BiConsumer<MediaType, byte[]> keep;

    /* default */ Recorder(
        final ServerHttpResponse response, final BiConsumer<MediaType, byte[]> keep) {
      super(response);
      this.keep = keep;
    }

    @Override
    public Mono<Void> writeWith(final Publisher<? extends DataBuffer> body) {
      return status(getDelegate()).is2xxSuccessful()
          ? DataBufferUtils.join(Flux.from(body))
              .flatMap(buffer -> {
                final byte[] bytes = new byte[buffer.readableByteCount()];
                buffer.read(bytes);
                DataBufferUtils.release(buffer);
                keep.accept(getHeaders().getContentType(), bytes);
                return super.writeWith(Mono.just(bufferFactory().wrap(bytes)));
              })
          : super.writeWith(body);
    }

    @Override
    public Mono<Void> setComplete() {
      if (status(getDelegate()).is2xxSuccessful()) {
        keep.accept(null, new byte[0]);
      }
      return super.setComplete();
    }
  }
}
