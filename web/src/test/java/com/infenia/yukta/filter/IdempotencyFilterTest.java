// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.config.YuktaProperties;
import com.infenia.yukta.plugin.control.ControlActor;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpResponse;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;

/** Tests for {@link IdempotencyFilter}. */
@SuppressWarnings("PMD.TooManyMethods")
class IdempotencyFilterTest {

  private static final String PATH = "/api/v1/supervisors";

  private final IdempotencyFilter filter = new IdempotencyFilter(properties());
  private final AtomicInteger calls = new AtomicInteger();

  /** Answers with the number of the call. */
  private final WebFilterChain counting =
      exchange -> {
        final var response = exchange.getResponse();
        response.setStatusCode(HttpStatus.CREATED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        final byte[] body =
            String.valueOf(calls.incrementAndGet()).getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
      };

  private static YuktaProperties properties() {
    return new Binder().bindOrCreate("yukta", YuktaProperties.class);
  }

  private MockServerHttpResponse send(
      final String path, final String key, final String actor, final WebFilterChain chain) {
    final MockServerWebExchange exchange =
        MockServerWebExchange.from(
            MockServerHttpRequest.method(HttpMethod.POST, URI.create(path))
                .header(IdempotencyFilter.HEADER, key));
    filter
        .filter(exchange, chain)
        .contextWrite(c -> c.put(ControlActor.CONTEXT_KEY, actor))
        .block();
    return exchange.getResponse();
  }

  private String body(final String path, final String key, final String actor) {
    return send(path, key, actor, counting).getBodyAsString().block();
  }

  @Test
  void repeatGetsTheFirstAnswer() {
    assertThat(body(PATH, "k", "me")).isEqualTo("1");

    final MockServerHttpResponse again = send(PATH, "k", "me", counting);

    assertThat(again.getBodyAsString().block()).isEqualTo("1");
    assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(again.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
  }

  @Test
  void keyCountsPerCallerAndUrl() {
    assertThat(body(PATH, "k", "me")).isEqualTo("1");
    assertThat(body(PATH, "k", "you")).isEqualTo("2");
    assertThat(body(PATH + "?version=2", "k", "me")).isEqualTo("3");
    assertThat(body(PATH, "other", "me")).isEqualTo("4");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/v1/sessions/s/workflows/w/executions",
        "/api/v1/assistant/proxy/x",
        "/api/agent/v1/mcp",
        "/api/v1/inputs/token-answer",
        "/api/v1/inputs/token%2Danswer",
        "/hooks/s/p"
      })
  void otherPathsAreLeftAlone(final String path) {
    assertThat(body(path, "k", "me")).isEqualTo("1");
    assertThat(body(path, "k", "me")).isEqualTo("2");
  }

  @Test
  void onlyPostWithKeyIsKept() {
    assertThat(body(PATH, " ", "me")).isEqualTo("1");
    assertThat(body(PATH, " ", "me")).isEqualTo("2");
    for (final var request :
        new MockServerHttpRequest[] {
          MockServerHttpRequest.post(PATH).build(),
          MockServerHttpRequest.get(PATH).header(IdempotencyFilter.HEADER, "k").build()
        }) {
      filter.filter(MockServerWebExchange.from(request), counting).block();
      filter.filter(MockServerWebExchange.from(request), counting).block();
    }
    assertThat(calls).hasValue(6);
  }

  @Test
  void refusesKeyThatIsTooLong() {
    assertThat(send(PATH, "k".repeat(256), "me", counting).getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void failedRequestRunsAgain() {
    final WebFilterChain failing =
        exchange -> {
          calls.incrementAndGet();
          return Problems.reject(exchange, HttpStatus.CONFLICT, "no");
        };
    final WebFilterChain failingEmpty =
        exchange -> {
          calls.incrementAndGet();
          exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
          return exchange.getResponse().setComplete();
        };

    send(PATH, "k", "me", failing);
    send(PATH, "k", "me", failingEmpty);

    assertThat(body(PATH, "k", "me")).isEqualTo("3");
  }

  @Test
  void answerWithoutBodyIsKeptToo() {
    final WebFilterChain empty =
        exchange -> {
          calls.incrementAndGet();
          return exchange.getResponse().setComplete();
        };

    send(PATH, "k", "me", empty);
    final MockServerHttpResponse again = send(PATH, "k", "me", empty);

    assertThat(calls).hasValue(1);
    assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
  }

  @Test
  void repeatWhileTheFirstStillRunsIsConflict() {
    final MockServerWebExchange first =
        MockServerWebExchange.from(
            MockServerHttpRequest.post(PATH).header(IdempotencyFilter.HEADER, "k"));
    final Disposable running =
        filter
            .filter(first, _ -> Mono.never())
            .contextWrite(c -> c.put(ControlActor.CONTEXT_KEY, "me"))
            .subscribe();

    final MockServerHttpResponse repeat = send(PATH, "k", "me", counting);
    assertThat(repeat.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(repeat.getBodyAsString().block()).contains("IDEMPOTENCY_IN_PROGRESS");

    running.dispose();
    assertThat(body(PATH, "k", "me")).isEqualTo("1");
  }
}
