// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.docs.ApiDeprecated;
import com.infenia.yukta.docs.DeprecatedOperations;
import com.infenia.yukta.service.metrics.ApiRequestMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.reactive.HandlerMapping;
import reactor.core.publisher.Mono;

class DeprecationFilterTest {

  private static final String SINCE = "2026-12-05";
  private static final String SUNSET = "2027-06-05";
  private static final String DEPRECATION = "Deprecation";

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private final WebTestClient client =
      WebTestClient.bindToController(new Endpoints(), new Retired())
          .webFilter(new DeprecationFilter(new ApiRequestMetrics(meters)))
          .build();

  @RestController
  /* default */ static class Endpoints {
    @ApiDeprecated(since = SINCE, sunset = SUNSET, replacement = "/api/v2/things/{id}")
    @GetMapping("/api/things/{id}")
    /* default */ String old(@PathVariable final String id) {
      return id;
    }

    @GetMapping("/api/current")
    /* default */ String current() {
      return "ok";
    }
  }

  @RestController
  @ApiDeprecated(since = SINCE, sunset = SUNSET)
  /* default */ static class Retired {
    @GetMapping("/api/retired")
    /* default */ String retired() {
      return "ok";
    }
  }

  @Test
  void deprecatedMethod_carriesTheHeadersAndIsCountedByRoute() {
    client
        .get()
        .uri("/api/things/7")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(
            DEPRECATION, "@" + LocalDate.parse(SINCE).atStartOfDay(ZoneOffset.UTC).toEpochSecond())
        .expectHeader()
        .valueEquals("Sunset", "Sat, 5 Jun 2027 00:00:00 GMT")
        .expectHeader()
        .valueEquals(HttpHeaders.LINK, "</api/v2/things/{id}>; rel=\"successor-version\"");

    assertThat(
            meters.counter(ApiRequestMetrics.DEPRECATED_METER, "route", "/api/things/{id}").count())
        .isEqualTo(1.0);
  }

  @Test
  void deprecatedController_marksEveryHandler_withoutLinkWhenNothingReplacesIt() {
    client
        .get()
        .uri("/api/retired")
        .exchange()
        .expectHeader()
        .exists(DEPRECATION)
        .expectHeader()
        .exists("Sunset")
        .expectHeader()
        .doesNotExist(HttpHeaders.LINK);
    assertThat(meters.find(ApiRequestMetrics.DEPRECATED_METER).counters()).hasSize(1);
  }

  @Test
  void currentEndpoint_carriesNoDeprecationAndIsNotCounted() {
    client
        .get()
        .uri("/api/current")
        .exchange()
        .expectHeader()
        .doesNotExist(DEPRECATION)
        .expectHeader()
        .doesNotExist("Sunset");
    assertThat(meters.find(ApiRequestMetrics.DEPRECATED_METER).counters()).isEmpty();
  }

  @Test
  void unmappedRequest_isLeftAlone() {
    client.get().uri("/api/nowhere").exchange().expectHeader().doesNotExist(DEPRECATION);
    assertThat(DeprecatedOperations.deprecation(null)).isNull();
    assertThat(DeprecatedOperations.deprecation("not a handler method")).isNull();
  }

  @Test
  void deprecatedHandlerWithoutPathPattern_isCountedAsUnknownRoute() throws NoSuchMethodException {
    final Method old = Endpoints.class.getDeclaredMethod("old", String.class);
    final MockServerWebExchange exchange =
        MockServerWebExchange.from(MockServerHttpRequest.get("/api/things/7"));
    exchange
        .getAttributes()
        .put(
            HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE,
            new HandlerMethod(new Endpoints(), old));

    new DeprecationFilter(new ApiRequestMetrics(meters))
        .filter(exchange, ex -> Mono.empty())
        .block();
    exchange.getResponse().setComplete().block();

    assertThat(exchange.getResponse().getHeaders().getFirst(DEPRECATION)).startsWith("@");
    assertThat(meters.counter(ApiRequestMetrics.DEPRECATED_METER, "route", "unknown").count())
        .isEqualTo(1.0);
  }

  @Test
  void sunsetSoonerThanTheMinimumWindow_isRefused() throws NoSuchMethodException {
    @ApiDeprecated(since = "2026-12-05", sunset = "2027-06-04")
    final class TooSoon {}

    final ApiDeprecated tooSoon = TooSoon.class.getAnnotation(ApiDeprecated.class);

    assertThatThrownBy(() -> ApiDeprecated.Dates.of(tooSoon))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("less than 6 months");
  }
}
