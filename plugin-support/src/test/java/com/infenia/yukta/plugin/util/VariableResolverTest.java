// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.store.SecretProvider;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Unit tests for {@link VariableResolver}. */
@NoArgsConstructor
@SuppressWarnings("PMD.TooManyMethods")
class VariableResolverTest {

  /** Mocked secret provider. */
  private SecretProvider secretProvider;

  /** Resolver instance for testing. */
  private VariableResolver resolver;

  @BeforeEach
  void setUp() {
    secretProvider = mock(SecretProvider.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    resolver = new VariableResolver(secretProvider);
  }

  @Test
  void testIsStatic() {
    assertThat(resolver.isStatic(123)).isTrue();
    assertThat(resolver.isStatic("static")).isTrue();
    assertThat(resolver.isStatic("${var}")).isFalse();
    assertThat(resolver.isStatic("decrypted:key")).isFalse();
  }

  @Test
  void testResolveLiteral() {
    StepVerifier.create(resolver.resolve(123)).expectNext(123).verifyComplete();
    StepVerifier.create(resolver.resolve("plain")).expectNext("plain").verifyComplete();
  }

  @Test
  void testResolveSecret() {
    when(secretProvider.getSecret(
            org.mockito.ArgumentMatchers.eq("mykey"), org.mockito.ArgumentMatchers.any()))
        .thenReturn(Mono.just("secret-val"));
    StepVerifier.create(resolver.resolve("decrypted:mykey"))
        .expectNext("secret-val")
        .verifyComplete();

    when(secretProvider.getSecret(
            org.mockito.ArgumentMatchers.eq("missing"), org.mockito.ArgumentMatchers.any()))
        .thenReturn(Mono.empty());
    StepVerifier.create(resolver.resolve("decrypted:missing"))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void testResolveExpression() {
    System.setProperty("yukta.var.yukta.test", "prop-val");
    StepVerifier.create(resolver.resolve("${sys.yukta.var.yukta.test}"))
        .expectNext("prop-val")
        .verifyComplete();

    StepVerifier.create(resolver.resolve("${sys.yukta.var.yukta.test:string}"))
        .expectNext("prop-val")
        .verifyComplete();

    // Edge cases for colons
    StepVerifier.create(resolver.resolve("${:nonexistent}"))
        .expectNext(":nonexistent")
        .verifyComplete();
    StepVerifier.create(resolver.resolve("${nonexistent:}"))
        .expectNext("nonexistent:")
        .verifyComplete();
    StepVerifier.create(resolver.resolve("${sys.yukta.var.yukta.test:unknownType}"))
        .expectComplete()
        .verify();
  }

  @Test
  void emptyValueCastToNumberResolvesToNothingInsteadOfFailing() {
    System.setProperty("yukta.var.t.empty", "");

    StepVerifier.create(resolver.resolve("${sys.yukta.var.t.empty:int}")).verifyComplete();
  }

  @Test
  void testResolveTypes() {
    System.setProperty("yukta.var.t.int", "123");
    System.setProperty("yukta.var.t.bool", "true");
    System.setProperty("yukta.var.t.long", "456");
    System.setProperty("yukta.var.t.double", "1.23");

    StepVerifier.create(resolver.resolve("${sys.yukta.var.t.int:int}"))
        .expectNext(123)
        .verifyComplete();
    StepVerifier.create(resolver.resolve("${sys.yukta.var.t.bool:bool}"))
        .expectNext(true)
        .verifyComplete();
    StepVerifier.create(resolver.resolve("${sys.yukta.var.t.long:long}"))
        .expectNext(456L)
        .verifyComplete();
    StepVerifier.create(resolver.resolve("${sys.yukta.var.t.double:double}"))
        .expectNext(1.23)
        .verifyComplete();

    System.setProperty("yukta.var.t.float", "4.56");
    StepVerifier.create(resolver.resolve("${sys.yukta.var.t.float:float}"))
        .expectNext(4.56)
        .verifyComplete();
    StepVerifier.create(resolver.resolve("${sys.yukta.var.t.int:integer}"))
        .expectNext(123)
        .verifyComplete();
    StepVerifier.create(resolver.resolve("${sys.yukta.var.t.bool:boolean}"))
        .expectNext(true)
        .verifyComplete();
  }

  @Test
  void testResolveInterpolation() {
    System.setProperty("yukta.var.p1", "v1");
    StepVerifier.create(resolver.resolve("prefix-${sys.yukta.var.p1}-suffix"))
        .expectNext("prefix-v1-suffix")
        .verifyComplete();

    StepVerifier.create(resolver.resolve("${sys.yukta.var.p1}-suffix"))
        .expectNext("v1-suffix")
        .verifyComplete();

    StepVerifier.create(resolver.resolve("prefix-${sys.yukta.var.p1}"))
        .expectNext("prefix-v1")
        .verifyComplete();
  }

  @Test
  void testSecurityBlacklist() {
    StepVerifier.create(resolver.resolve("${env.DB_PASSWORD}"))
        .expectError(SecurityException.class)
        .verify();
    StepVerifier.create(resolver.resolve("${env.GITHUB_TOKEN}"))
        .expectError(SecurityException.class)
        .verify();
    StepVerifier.create(resolver.resolve("${sys.app.secret}"))
        .expectError(SecurityException.class)
        .verify();
  }

  @Test
  void testBlacklistDoesNotRejectLiteralKeysThatMerelyContainSensitiveWords() {
    StepVerifier.create(resolver.resolve("${DB_PASSWORD}"))
        .expectNext("DB_PASSWORD")
        .verifyComplete();
  }

  @Test
  void testEnvAndSysAreAllowlisted() {
    StepVerifier.create(resolver.resolve("${env.DATABASE_URL}"))
        .expectError(SecurityException.class)
        .verify();
    StepVerifier.create(resolver.resolve("${sys.os.name}")).expectNextCount(1).verifyComplete();
    StepVerifier.create(resolver.resolve("${sys.java.class.path}"))
        .expectError(SecurityException.class)
        .verify();
    System.setProperty("app.region", "eu");
    StepVerifier.create(resolver.resolve("${sys.app.region}"))
        .expectError(SecurityException.class)
        .verify();
    System.setProperty("yukta.variables.allowed", "other, app.region");
    try {
      StepVerifier.create(resolver.resolve("${sys.app.region}")).expectNext("eu").verifyComplete();
    } finally {
      System.clearProperty("yukta.variables.allowed");
      System.clearProperty("app.region");
    }
  }

  @Test
  void testResolveContext() {
    StepVerifier.create(
            resolver.resolve("${context.myVar}").contextWrite(ctx -> ctx.put("myVar", "ctx-val")))
        .expectNext("ctx-val")
        .verifyComplete();
  }

  @Test
  void testResolveEnv() {
    // Hard to set env deterministically but can check prefix
    StepVerifier.create(resolver.resolve("${env.PATH}")).expectNextCount(1).verifyComplete();
  }

  @Test
  void testResolveSecretInExpression() {
    when(secretProvider.getSecret(
            org.mockito.ArgumentMatchers.eq("pass"), org.mockito.ArgumentMatchers.any()))
        .thenReturn(Mono.just("p123"));
    StepVerifier.create(resolver.resolve("${decrypted:pass}")).expectNext("p123").verifyComplete();
  }

  @Test
  void testResolveSecretPassesTheCaller() {
    when(secretProvider.getSecret(
            "pass", new com.infenia.yukta.plugin.store.SecretContext(null, "s1", "w1", "n1")))
        .thenReturn(Mono.just("scoped"));
    StepVerifier.create(
            resolver
                .resolve("decrypted:pass")
                .contextWrite(
                    reactor.util.context.Context.of(
                        "sessionId", "s1", "workflowId", "w1", "nodeId", "n1")))
        .expectNext("scoped")
        .verifyComplete();
  }

  @Test
  void testResolveStaticKeyInExpression() {
    StepVerifier.create(resolver.resolve("${my-static-item}"))
        .expectNext("my-static-item")
        .verifyComplete();
  }

  @Test
  void testResolveMissingSysProp() {
    StepVerifier.create(resolver.resolve("${sys.yukta.var.nonexistent}")).expectComplete().verify();
  }

  @Test
  void testResolveMissingEnv() {
    StepVerifier.create(resolver.resolve("${env.YUKTA_VAR_NONEXISTENT}")).expectComplete().verify();
  }

  @Test
  void testResolveMissingContext() {
    StepVerifier.create(resolver.resolve("${context.nonexistent}")).expectComplete().verify();
  }

  // --- message-aware resolution ---

  private static Message<?> testMessage(final Object payload, final Map<String, Object> metadata) {
    return DefaultMessage.create(UUID.randomUUID(), payload).withMetadata(metadata);
  }

  @Test
  void testResolveWholePayload() {
    final Message<?> message = testMessage("payload-value", Map.of());
    StepVerifier.create(resolver.resolve("${payload}", message))
        .expectNext("payload-value")
        .verifyComplete();
  }

  @Test
  void testResolvePayloadField() {
    final Message<?> message = testMessage(Map.of("version", "1.2.3"), Map.of());
    StepVerifier.create(resolver.resolve("${payload.version}", message))
        .expectNext("1.2.3")
        .verifyComplete();
  }

  @Test
  void testResolveNestedPayloadField() {
    final Message<?> message =
        testMessage(Map.of("build", Map.of("artifact", "app.jar")), Map.of());
    StepVerifier.create(resolver.resolve("${payload.build.artifact}", message))
        .expectNext("app.jar")
        .verifyComplete();
  }

  @Test
  void testResolvePayloadFieldCastsToStringByDefault() {
    final Message<?> message = testMessage(Map.of("count", 42), Map.of());
    StepVerifier.create(resolver.resolve("${payload.count}", message))
        .expectNext("42")
        .verifyComplete();
  }

  @Test
  void testResolvePayloadFieldWithTypeSuffixPreservesType() {
    final Message<?> message = testMessage(Map.of("count", 42), Map.of());
    StepVerifier.create(resolver.resolve("${payload.count:int}", message))
        .expectNext(42)
        .verifyComplete();
  }

  @Test
  void testResolveMetadataEntry() {
    final Message<?> message = testMessage("payload", Map.of("executionId", "exec-7"));
    StepVerifier.create(resolver.resolve("${metadata.executionId}", message))
        .expectNext("exec-7")
        .verifyComplete();
  }

  @Test
  void testResolvePayloadInterpolation() {
    final Message<?> message = testMessage(Map.of("version", "2.0"), Map.of());
    StepVerifier.create(resolver.resolve("release-${payload.version}-final", message))
        .expectNext("release-2.0-final")
        .verifyComplete();
  }

  @Test
  void testResolveMissingPayloadFieldIsEmpty() {
    final Message<?> message = testMessage(Map.of("other", "x"), Map.of());
    StepVerifier.create(resolver.resolve("${payload.missing}", message)).expectComplete().verify();
  }

  @Test
  void testResolveMissingMetadataKeyIsEmpty() {
    final Message<?> message = testMessage("payload", Map.of());
    StepVerifier.create(resolver.resolve("${metadata.missing}", message)).expectComplete().verify();
  }

  @Test
  void testResolvePayloadPathOnNonMapPayloadIsEmpty() {
    final Message<?> message = testMessage("plain-string", Map.of());
    StepVerifier.create(resolver.resolve("${payload.field}", message)).expectComplete().verify();
  }

  @Test
  void testResolveNestedPathThroughMissingIntermediateIsEmpty() {
    final Message<?> message = testMessage(Map.of("a", "leaf"), Map.of());
    StepVerifier.create(resolver.resolve("${payload.b.c}", message)).expectComplete().verify();
  }

  @Test
  void testResolveNullWholePayloadIsEmpty() {
    final Message<?> message = testMessage(null, Map.of());
    StepVerifier.create(resolver.resolve("${payload}", message)).expectComplete().verify();
  }

  @Test
  void testResolvePayloadKeyWithoutMessageFallsBackToLiteral() {
    StepVerifier.create(resolver.resolve("${payload.version}", null))
        .expectNext("payload.version")
        .verifyComplete();
  }

  @Test
  void testResolveNonMessageKeyWithMessageFallsBackToLiteral() {
    final Message<?> message = testMessage("payload", Map.of());
    StepVerifier.create(resolver.resolve("${some-static-item}", message))
        .expectNext("some-static-item")
        .verifyComplete();
  }

  @Test
  void testPayloadAndMetadataKeysAreNotFilteredBySecretBlacklist() {
    final Message<?> message = testMessage(Map.of("keyword", "k1"), Map.of("monkey", "m1"));
    StepVerifier.create(resolver.resolve("${payload.keyword}", message))
        .expectNext("k1")
        .verifyComplete();
    StepVerifier.create(resolver.resolve("${metadata.monkey}", message))
        .expectNext("m1")
        .verifyComplete();
  }

  @Test
  void contextVariables_readNumbersAndFlags() {
    StepVerifier.create(resolver.resolve("${context.n}").contextWrite(ctx -> ctx.put("n", 7)))
        .expectNext("7")
        .verifyComplete();
    StepVerifier.create(resolver.resolve("${context.f}").contextWrite(ctx -> ctx.put("f", true)))
        .expectNext("true")
        .verifyComplete();
  }

  @Test
  void startVariables_readNestedPathsOfTheRunsStartPayload() {
    final Map<String, Object> start = Map.of("project", "/p", "ci", Map.of("branch", "main"));

    StepVerifier.create(
            resolver
                .resolve("${start.project}")
                .contextWrite(ctx -> ctx.put(VariableResolver.START_PAYLOAD_KEY, start)))
        .expectNext("/p")
        .verifyComplete();
    StepVerifier.create(
            resolver
                .resolve("on ${start.ci.branch} in ${start.project}")
                .contextWrite(ctx -> ctx.put(VariableResolver.START_PAYLOAD_KEY, start)))
        .expectNext("on main in /p")
        .verifyComplete();
  }

  @Test
  void startVariables_resolveToNothing_forEngineEntriesMissingPathsAndRunsWithoutPayload() {
    final Map<String, Object> start = Map.of("yukta.depth", 2, "yukta", Map.of("x", 1));

    StepVerifier.create(
            resolver
                .resolve("${start.yukta.depth}")
                .contextWrite(ctx -> ctx.put(VariableResolver.START_PAYLOAD_KEY, start)))
        .expectComplete()
        .verify();
    StepVerifier.create(
            resolver
                .resolve("${start.nope}")
                .contextWrite(ctx -> ctx.put(VariableResolver.START_PAYLOAD_KEY, start)))
        .expectComplete()
        .verify();
    StepVerifier.create(resolver.resolve("${start.project}")).expectComplete().verify();
  }

  @Test
  void contextVariables_hideEngineEntriesAndObjects() {
    StepVerifier.create(
            resolver
                .resolve("${context.yukta.control.actor}")
                .contextWrite(ctx -> ctx.put("yukta.control.actor", "key:admin")))
        .expectComplete()
        .verify();
    StepVerifier.create(
            resolver
                .resolve("${context.beat}")
                .contextWrite(ctx -> ctx.put("beat", (Runnable) () -> {})))
        .expectComplete()
        .verify();
  }

  @Test
  void resolvesEveryEnvelopeFieldOfTheMessage() {
    final Message<?> message =
        DefaultMessage.builder()
            .id("m1")
            .traceId("t1")
            .correlationId("c1")
            .replyTo("r1")
            .timestamp(Instant.parse("2026-01-02T03:04:05Z"))
            .expiration(99L)
            .contentType("text/plain")
            .sourceNodeId("n1")
            .sourcePort("out")
            .workflowId("w1")
            .messageHistory(List.of("a", "b"))
            .sequenceId("s1")
            .sequenceNumber(2)
            .sequenceSize(3)
            .priority(7)
            .retryCount(1)
            .origDest("d1")
            .failureReason("why")
            .metadata(Map.of())
            .build();
    // untyped results are text, as for every other key
    final Map<String, Object> expected =
        Map.ofEntries(
            Map.entry("id", "m1"),
            Map.entry("traceId", "t1"),
            Map.entry("correlationId", "c1"),
            Map.entry("replyTo", "r1"),
            Map.entry("timestamp", "2026-01-02T03:04:05Z"),
            Map.entry("expiration", "99"),
            Map.entry("formatIndicator", "text/plain"),
            Map.entry("sourceNodeId", "n1"),
            Map.entry("sourcePort", "out"),
            Map.entry("workflowId", "w1"),
            Map.entry("messageHistory", "[a, b]"),
            Map.entry("sequenceId", "s1"),
            Map.entry("sequenceNumber", "2"),
            Map.entry("sequenceSize", "3"),
            Map.entry("priority", "7"),
            Map.entry("retryCount", "1"),
            Map.entry("origDest", "d1"),
            Map.entry("failureReason", "why"));
    expected.forEach((field, value) ->
        assertThat(resolver.resolve("${message." + field + "}", message).block())
            .as(field)
            .isEqualTo(value));
    assertThat(resolver.resolve("key-${message.id}-${message.retryCount}", message).block())
        .isEqualTo("key-m1-1");
    assertThat(resolver.resolve("${message.priority:int}", message).block()).isEqualTo(7);
    // an unknown field stays literal, like any unknown key; a null field resolves to nothing
    assertThat(resolver.resolve("${message.nope}", message).block()).isEqualTo("message.nope");
    StepVerifier.create(resolver.resolve("${message.traceId}", DefaultMessage.create(null, "x")))
        .verifyComplete();
  }
}
