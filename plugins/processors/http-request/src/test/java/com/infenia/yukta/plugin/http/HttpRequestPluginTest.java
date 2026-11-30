// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.PluginMetricsReporter;
import com.infenia.yukta.plugin.exception.WorkflowExecutionException;
import com.infenia.yukta.plugin.util.VariableResolver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

@SuppressWarnings({"PMD.TooManyMethods", "PMD.AvoidDuplicateLiterals", "unchecked"})
@NoArgsConstructor
class HttpRequestPluginTest {

  private final HttpRequestGateway gateway = mock(HttpRequestGateway.class);
  private final VariableResolver resolver = mock(VariableResolver.class);
  private HttpRequestPlugin plugin;

  @BeforeEach
  void setUp() {
    plugin = new HttpRequestPlugin(gateway, resolver);
    when(resolver.resolve(any(), any()))
        .thenAnswer(inv -> {
          final Object arg = inv.getArgument(0);
          return Mono.justOrEmpty(arg);
        });
  }

  private static Message<?> input() {
    return DefaultMessage.create(UUID.randomUUID(), "in");
  }

  private static HttpRequestResult okResult(final String body, final boolean json) {
    return new HttpRequestResult(200, Map.of("h", "v"), json, body);
  }

  private Flux<Message<?>> run(final Map<String, Object> config) {
    return plugin.process(Flux.just(input()), NodeConfig.of(config));
  }

  private int peakConcurrency(final Map<String, Object> config, final int count) {
    final AtomicInteger inFlight = new AtomicInteger();
    final AtomicInteger peak = new AtomicInteger();
    when(gateway.execute(any()))
        .thenAnswer(invocation ->
            Mono.defer(() -> {
              peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
              return Mono.just(okResult("x", false))
                  .delayElement(Duration.ofMillis(20))
                  .doOnTerminate(inFlight::decrementAndGet);
            }));
    StepVerifier.create(
            plugin.process(Flux.range(0, count).map(i -> input()), NodeConfig.of(config)))
        .expectNextCount(count)
        .verifyComplete();
    return peak.get();
  }

  @Test
  void handlesAtMostTheConfiguredNumberOfRequestsAtOnce() {
    assertThat(peakConcurrency(Map.of("url", "http://x/y", "concurrency", 3), 20)).isBetween(2, 3);
  }

  @Test
  void withoutConcurrencySixteenRequestsAreInFlightAtMost() {
    assertThat(peakConcurrency(Map.of("url", "http://x/y"), 60))
        .isLessThanOrEqualTo(16)
        .isGreaterThan(4);
  }

  @Test
  void validateConfigRejectsNonPositiveConcurrency() {
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(Map.of("url", "http://x/y", "concurrency", -1))))
        .expectErrorMessage("concurrency must be a positive whole number, got: -1")
        .verify();
  }

  @Test
  void responseMediaTypeBecomesTheFormatIndicator() {
    when(gateway.execute(any()))
        .thenReturn(
            Mono.just(
                new HttpRequestResult(
                    200, Map.of("content-type", "application/json; charset=utf-8"), true, "{}")));
    StepVerifier.create(run(Map.of("url", "http://x/y")))
        .assertNext(m -> assertThat(m.contentType()).isEqualTo("application/json"))
        .verifyComplete();

    when(gateway.execute(any())).thenReturn(Mono.just(okResult("x", false)));
    StepVerifier.create(run(Map.of("url", "http://x/y")))
        .assertNext(m -> assertThat(m.contentType()).isNull())
        .verifyComplete();
  }

  /** The request headers sent for a body, from a message with the given formatIndicator. */
  private Map<String, String> sentHeaders(
      final Object body, final String format, final Map<String, Object> headers) {
    final ArgumentCaptor<HttpRequestSpec> spec = ArgumentCaptor.forClass(HttpRequestSpec.class);
    when(gateway.execute(spec.capture())).thenReturn(Mono.just(okResult("x", false)));
    StepVerifier.create(
            plugin.process(
                Flux.just(input().withContentType(format)),
                NodeConfig.of(
                    Map.of(
                        "url", "http://x/y", "method", "POST", "body", body, "headers", headers))))
        .expectNextCount(1)
        .verifyComplete();
    return spec.getValue().headers();
  }

  @Test
  void textBodyIsSentWithTheMessagesFormatUnlessContentTypeIsSet() {
    assertThat(sentHeaders("{}", "application/json", Map.of()))
        .containsEntry("Content-Type", "application/json");
    assertThat(sentHeaders("{}", "application/json", Map.of("content-type", "text/csv")))
        .containsExactly(Map.entry("content-type", "text/csv"));
    assertThat(sentHeaders(Map.of("a", 1), "text/plain", Map.of())).isEmpty();
    assertThat(sentHeaders("{}", null, Map.of())).isEmpty();
  }

  @Test
  void metadataDescribesPlugin() {
    assertThat(plugin.getType()).isEqualTo("HTTP_REQUEST");
    assertThat(plugin.describe().description()).isNotBlank();
    assertThat(plugin.describe().usagePattern()).contains("url");
  }

  @Test
  void outputPortsFollowRouteByStatus() {
    assertThat(plugin.getOutputPorts(NodeConfig.of(Map.of()))).containsExactly("default");
    assertThat(plugin.getOutputPorts(NodeConfig.of(Map.of("routeByStatus", true))))
        .containsExactly("success", "failure");
  }

  @Test
  void successParsesJsonBodyAndResolvesRequest() {
    when(gateway.execute(any())).thenReturn(Mono.just(okResult("{\"a\":1}", true)));
    final Map<String, Object> config =
        Map.of(
            "url",
            "http://x/y",
            "method",
            "post",
            "headers",
            Map.of("A", "b"),
            "body",
            Map.of("k", "v"),
            "timeout",
            5);

    StepVerifier.create(run(config))
        .assertNext(m -> {
          final Map<String, Object> payload = (Map<String, Object>) m.payload();
          assertThat(payload)
              .containsEntry("status", 200)
              .containsEntry("success", true)
              .containsEntry("body", Map.of("a", 1));
          assertThat(m.metadata()).containsEntry("status", 200);
          assertThat(m.sourcePort()).isEqualTo("default");
        })
        .verifyComplete();

    final ArgumentCaptor<HttpRequestSpec> spec = ArgumentCaptor.forClass(HttpRequestSpec.class);
    org.mockito.Mockito.verify(gateway).execute(spec.capture());
    assertThat(spec.getValue().method()).isEqualTo("POST");
    assertThat(spec.getValue().url()).isEqualTo("http://x/y");
    assertThat(spec.getValue().headers()).containsEntry("A", "b");
    assertThat(spec.getValue().body()).isEqualTo(Map.of("k", "v"));
    assertThat(spec.getValue().timeout()).isEqualTo(Duration.ofSeconds(5));
  }

  @Test
  void textBodyAndDefaultsWithoutHeadersOrBody() {
    when(gateway.execute(any())).thenReturn(Mono.just(okResult("plain", false)));

    StepVerifier.create(run(Map.of("url", "http://x")))
        .assertNext(
            m -> assertThat((Map<String, Object>) m.payload()).containsEntry("body", "plain"))
        .verifyComplete();
    final ArgumentCaptor<HttpRequestSpec> spec = ArgumentCaptor.forClass(HttpRequestSpec.class);
    org.mockito.Mockito.verify(gateway).execute(spec.capture());
    assertThat(spec.getValue().method()).isEqualTo("GET");
    assertThat(spec.getValue().body()).isNull();
    assertThat(spec.getValue().timeout()).isEqualTo(Duration.ofSeconds(30));
  }

  @Test
  void invalidJsonBodyFallsBackToText() {
    when(gateway.execute(any())).thenReturn(Mono.just(okResult("{oops", true)));

    StepVerifier.create(run(Map.of("url", "http://x")))
        .assertNext(
            m -> assertThat((Map<String, Object>) m.payload()).containsEntry("body", "{oops"))
        .verifyComplete();
  }

  @Test
  void errorModeFailsOnNon2xx() {
    when(gateway.execute(any()))
        .thenReturn(Mono.just(new HttpRequestResult(500, Map.of(), false, "boom")));

    StepVerifier.create(run(Map.of("url", "http://x")))
        .expectErrorSatisfies(e ->
            assertThat(e)
                .isInstanceOf(WorkflowExecutionException.class)
                .hasMessageContaining("500"))
        .verify();
  }

  @Test
  void errorModePropagatesTransportErrors() {
    when(gateway.execute(any())).thenReturn(Mono.error(new IllegalStateException("down")));

    StepVerifier.create(run(Map.of("url", "http://x")))
        .expectError(IllegalStateException.class)
        .verify();
  }

  @Test
  void continueModeRoutesFailureAndSuccess() {
    final Map<String, Object> config =
        Map.of("url", "http://x", "failureMode", "continue", "routeByStatus", true);

    when(gateway.execute(any()))
        .thenReturn(Mono.just(new HttpRequestResult(404, Map.of(), false, "nf")));
    StepVerifier.create(run(config))
        .assertNext(m -> assertThat(m.sourcePort()).isEqualTo("failure"))
        .verifyComplete();

    when(gateway.execute(any())).thenReturn(Mono.just(okResult("ok", false)));
    StepVerifier.create(run(config))
        .assertNext(m -> assertThat(m.sourcePort()).isEqualTo("success"))
        .verifyComplete();
  }

  @Test
  void continueModeTurnsTransportErrorIntoStatusZero() {
    when(gateway.execute(any())).thenReturn(Mono.error(new IllegalStateException("down")));

    StepVerifier.create(run(Map.of("url", "http://x", "failureMode", "CONTINUE")))
        .assertNext(m -> {
          final Map<String, Object> payload = (Map<String, Object>) m.payload();
          assertThat(payload).containsEntry("status", 0).containsEntry("success", false);
          assertThat((String) payload.get("body")).contains("down");
        })
        .verifyComplete();
  }

  @Test
  void nonPositiveTimeoutFailsAtRuntime() {
    StepVerifier.create(run(Map.of("url", "http://x", "timeout", 0)))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void validateConfigAcceptsValid() {
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(Map.of("url", "u", "timeout", 3))))
        .verifyComplete();
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(
                    Map.of("url", "u", "failureMode", "CONTINUE", "routeByStatus", true))))
        .verifyComplete();
  }

  @Test
  void validateConfigRejectsInvalid() {
    for (final Map<String, Object> bad :
        List.<Map<String, Object>>of(
            Map.of(),
            Map.of("url", "u", "timeout", 0),
            Map.of("url", "u", "routeByStatus", true),
            Map.of("url", "u", "failureMode", "nope"))) {
      StepVerifier.create(plugin.validateConfig(NodeConfig.of(bad)))
          .expectError(IllegalArgumentException.class)
          .verify();
    }
  }

  @Test
  void defaultTimeout_followsTheRequestTimeoutPlusMargin() {
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of()))).isEqualTo(Duration.ofSeconds(35));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of("timeout", 120))))
        .isEqualTo(Duration.ofSeconds(125));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of("timeout", 0))))
        .isEqualTo(Duration.ofSeconds(35));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of("timeout", "#{expr}"))))
        .isEqualTo(Duration.ofSeconds(35));
  }

  @Test
  void declaresConfigSchema() {
    final var schema = plugin.getConfigSchema();
    org.junit.jupiter.api.Assertions.assertTrue(
        schema.stream().anyMatch(f -> f.required() && "url".equals(f.name())),
        "url must be a required field");
  }

  private static ObjectProvider<PluginMetricsReporter> provider(final List<String> counts) {
    final StaticListableBeanFactory factory = new StaticListableBeanFactory();
    factory.addBean(
        "reporter", (PluginMetricsReporter) (node, metric, tag) -> counts.add(metric + ":" + tag));
    return factory.getBeanProvider(PluginMetricsReporter.class);
  }

  @Test
  void springConstructorReportsMetrics() {
    final List<String> counts = new ArrayList<>();
    plugin = new HttpRequestPlugin(gateway, resolver, provider(counts), new ObjectMapper());
    when(gateway.execute(any())).thenReturn(Mono.just(okResult("{}", true)));
    StepVerifier.create(run(Map.of("url", "http://x/y"))).expectNextCount(1).verifyComplete();
    assertThat(counts).containsExactly("http:OK");
    assertThat(
            new HttpRequestPlugin(
                gateway,
                resolver,
                new StaticListableBeanFactory().getBeanProvider(PluginMetricsReporter.class),
                new ObjectMapper()))
        .isNotNull();
  }

  @Test
  void tierAndRestriction() {
    assertThat(plugin.getTier()).isEqualTo(com.infenia.yukta.plugin.core.PluginTier.EXTENDED);
    assertThat(plugin.isRestricted()).isEqualTo(true);
  }
}
