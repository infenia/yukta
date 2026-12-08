// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.control.Principal;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.PluginMetricsReporter;
import com.infenia.yukta.plugin.core.WorkflowContext;
import com.infenia.yukta.plugin.exception.WorkflowExecutionException;
import com.infenia.yukta.plugin.input.InputExpiredException;
import com.infenia.yukta.plugin.input.InputGateway;
import com.infenia.yukta.plugin.input.InputKind;
import com.infenia.yukta.plugin.input.InputRequestSpec;
import com.infenia.yukta.plugin.input.InputResponse;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.plugin.util.VariableResolver;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

@SuppressWarnings({
  "PMD.TooManyMethods",
  "PMD.AvoidDuplicateLiterals",
  "PMD.TooManyStaticImports",
  "PMD.ExcessiveImports",
  "unchecked"
})
@NoArgsConstructor
class McpToolCallPluginTest {

  private final McpClientGateway gateway = mock(McpClientGateway.class);
  private final VariableResolver resolver = mock(VariableResolver.class);
  private final PluginMetricsReporter reporter = mock(PluginMetricsReporter.class);
  private static final Context NODE =
      Context.of("sessionId", "s", "workflowId", "w", "executionId", "e", "nodeId", "n");

  private final InputGateway inputGateway = mock(InputGateway.class);
  private McpToolCallPlugin plugin;

  @BeforeEach
  void setUp() {
    final ObjectProvider<PluginMetricsReporter> reporters = mock(ObjectProvider.class);
    when(reporters.getIfAvailable(any())).thenReturn(reporter);
    final ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters =
        mock(ObjectProvider.class);
    final ObjectProvider<InputGateway> inputs = mock(ObjectProvider.class);
    when(inputs.getIfAvailable()).thenReturn(inputGateway);
    plugin = new McpToolCallPlugin(gateway, resolver, reporters, meters, inputs);
    when(resolver.resolve(any(), any()))
        .thenAnswer(inv -> Mono.justOrEmpty(inv.<Object>getArgument(0)));
  }

  private static Message<?> input() {
    return DefaultMessage.create(UUID.randomUUID(), Map.of("city", "Pune"));
  }

  private static Map<String, Object> config(final Object... extra) {
    final Map<String, Object> config = new java.util.concurrent.ConcurrentHashMap<>();
    config.put("url", "http://localhost/mcp");
    config.put("tool", "weather");
    for (int i = 0; i + 1 < extra.length; i += 2) {
      config.put((String) extra[i], extra[i + 1]);
    }
    return config;
  }

  private static McpCallResult success() {
    return new McpCallResult(false, "sunny", List.of(), null, null);
  }

  private static McpCallResult bad() {
    return new McpCallResult(true, "boom", List.of(), null, "boom");
  }

  private int peakConcurrency(final Map<String, Object> config, final int count) {
    final AtomicInteger inFlight = new AtomicInteger();
    final AtomicInteger peak = new AtomicInteger();
    when(gateway.call(any(), any()))
        .thenAnswer(invocation ->
            Mono.defer(() -> {
              peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
              return Mono.just(success())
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
  void budgetedNodeStaysOnTheControlPlane() {
    assertThat(
            plugin.requiresControlPlane(
                NodeConfig.of(Map.<String, Object>of("budget", Map.of("maxCalls", 1)))))
        .isTrue();
    assertThat(plugin.requiresControlPlane(NodeConfig.of(Map.of()))).isFalse();
  }

  @Test
  void handlesAtMostTheConfiguredNumberOfCallsAtOnce() {
    assertThat(peakConcurrency(config("concurrency", 3), 20)).isBetween(2, 3);
  }

  @Test
  void withoutConcurrencySixteenCallsAreInFlightAtMost() {
    assertThat(peakConcurrency(config(), 60)).isLessThanOrEqualTo(16).isGreaterThan(4);
  }

  @Test
  void validateConfigAcceptsToolFromMessageWithoutGuard() {
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("tool", "${payload.tool}"))))
        .verifyComplete();
  }

  @Test
  void validateConfigRejectsNonPositiveConcurrency() {
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("concurrency", 0))))
        .expectErrorMessage("concurrency must be a positive whole number, got: 0")
        .verify();
  }

  @Test
  void allowedTools_refuseOtherTools_withoutCallingTheServer() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));

    StepVerifier.create(
            plugin.process(
                Flux.just(input()), NodeConfig.of(config("allowedTools", List.of("weather")))))
        .expectNextCount(1)
        .verifyComplete();

    StepVerifier.create(
            plugin.process(
                Flux.just(input()),
                NodeConfig.of(config("allowedTools", List.of("search", "read")))))
        .verifyErrorSatisfies(e ->
            assertThat(e)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'weather' is not in allowedTools"));
    verify(gateway, org.mockito.Mockito.times(1)).call(any(), any());

    // an empty list restricts nothing
    StepVerifier.create(
            plugin.process(Flux.just(input()), NodeConfig.of(config("allowedTools", List.of()))))
        .expectNextCount(1)
        .verifyComplete();
  }

  private static InputResponse answer(final String decision, final String text) {
    return new InputResponse(
        "r1",
        decision,
        text,
        Map.of(),
        new Principal(Principal.Kind.HUMAN, "op"),
        null,
        null,
        java.time.Instant.EPOCH);
  }

  @Test
  void requireApproval_asksHighRiskApprovalThenCalls() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    when(inputGateway.ask(any())).thenReturn(Mono.just(answer("approve", null)));

    StepVerifier.create(
            plugin
                .process(
                    Flux.just(input()),
                    NodeConfig.of(config("requireApproval", List.of("weather"))))
                .contextWrite(NODE))
        .expectNextCount(1)
        .verifyComplete();

    final var captor = ArgumentCaptor.forClass(InputRequestSpec.class);
    verify(inputGateway).ask(captor.capture());
    final InputRequestSpec spec = captor.getValue();
    assertThat(spec.kind()).isEqualTo(InputKind.APPROVAL);
    assertThat(spec.risk()).isEqualTo(InputRisk.HIGH);
    assertThat(spec.options()).isEmpty();
    assertThat(spec.ttl()).isEqualTo(Duration.ofSeconds(3600));
    assertThat(spec.prompt()).contains("weather");
    assertThat(spec.context()).containsEntry("signal", "approve").containsEntry("tool", "weather");
    verify(gateway).call(any(), any());
  }

  @Test
  void requireApproval_rejectRefusesTheCall() {
    when(inputGateway.ask(any())).thenReturn(Mono.just(answer("reject", "no")));

    StepVerifier.create(
            plugin
                .process(Flux.just(input()), NodeConfig.of(config("requireApproval", List.of("*"))))
                .contextWrite(NODE))
        .verifyErrorSatisfies(e -> assertThat(e).hasMessageContaining("was rejected: no"));
    verify(gateway, org.mockito.Mockito.never()).call(any(), any());
  }

  @Test
  void requireApproval_noAnswerRefusesTheCall_andOtherToolsAreNotHeld() {
    when(inputGateway.ask(any()))
        .thenReturn(Mono.error(new InputExpiredException("r1", "expired")));
    StepVerifier.create(
            plugin
                .process(
                    Flux.just(input()),
                    NodeConfig.of(
                        config("requireApproval", List.of("weather"), "approvalTimeoutSeconds", 1)))
                .contextWrite(NODE))
        .verifyErrorSatisfies(e -> assertThat(e).hasMessageContaining("within"));

    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    StepVerifier.create(
            plugin
                .process(
                    Flux.just(input()), NodeConfig.of(config("requireApproval", List.of("search"))))
                .contextWrite(NODE))
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void requireApproval_withoutGatewayFailsClearly() {
    final ObjectProvider<InputGateway> none = mock(ObjectProvider.class);
    final var bare =
        new McpToolCallPlugin(
            gateway, resolver, mock(ObjectProvider.class), mock(ObjectProvider.class), none);
    StepVerifier.create(
            bare.process(
                    Flux.just(input()),
                    NodeConfig.of(config("requireApproval", List.of("weather"))))
                .contextWrite(NODE))
        .verifyErrorSatisfies(e -> assertThat(e).hasMessageContaining("No InputGateway"));
  }

  @Test
  void askForInput_isServedByTheNodeNotTheServer() {
    when(inputGateway.ask(any())).thenReturn(Mono.just(answer("yes", "do it")));
    when(resolver.resolve(any(), any()))
        .thenAnswer(inv -> Mono.justOrEmpty(inv.<Object>getArgument(0)));

    final var results =
        plugin
            .process(
                Flux.just(input()),
                NodeConfig.of(
                    config(
                        "tool",
                        "ask_for_input",
                        "allowAskInput",
                        true,
                        "arguments",
                        Map.of("prompt", "Proceed?"))))
            .contextWrite(NODE)
            .collectList()
            .block();

    assertThat(results).hasSize(1);
    assertThat(String.valueOf(results.getFirst().payload())).contains("yes: do it");
    verify(gateway, org.mockito.Mockito.never()).call(any(), any());
  }

  @Test
  void askForInput_unansweredUnderDefaultFailureModeEmitsFailureMessage() {
    when(inputGateway.ask(any()))
        .thenReturn(Mono.error(new InputExpiredException("r1", "expired")));
    when(resolver.resolve(any(), any()))
        .thenAnswer(inv -> Mono.justOrEmpty(inv.<Object>getArgument(0)));

    final var results =
        plugin
            .process(
                Flux.just(input()),
                NodeConfig.of(
                    config(
                        "tool",
                        "ask_for_input",
                        "allowAskInput",
                        true,
                        "arguments",
                        Map.of("prompt", "Proceed?"))))
            .contextWrite(NODE)
            .collectList()
            .block();

    assertThat(results).hasSize(1);
    assertThat(String.valueOf(results.getFirst().payload())).contains("success=false");
    verify(gateway, org.mockito.Mockito.never()).call(any(), any());
  }

  @Test
  void askForInput_isOffUnlessAllowed() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    StepVerifier.create(
            plugin
                .process(Flux.just(input()), NodeConfig.of(config("tool", "ask_for_input")))
                .contextWrite(NODE))
        .expectNextCount(1)
        .verifyComplete();
    verify(inputGateway, org.mockito.Mockito.never()).ask(any());
  }

  @Test
  void askForInput_extendsTheNodeTimeoutAndIsValidated() {
    assertThat(
            plugin.getDefaultTimeout(
                NodeConfig.of(config("allowAskInput", true, "inputTtlSeconds", 100))))
        .isEqualTo(Duration.ofSeconds(165));
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("allowAskInput", "yes"))))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(config("allowAskInput", true, "inputMaxAsks", 0))))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("allowAskInput", true))))
        .verifyComplete();
  }

  @Test
  void requireApproval_isValidatedAndExtendsTheNodeTimeout() {
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("requireApproval", "weather"))))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(
                    config("requireApproval", List.of("a"), "approvalTimeoutSeconds", 0))))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(
                    config("requireApproval", List.of("a"), "approvalTimeoutSeconds", 30))))
        .verifyComplete();
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(config("requireApproval", List.of("a")))))
        .isEqualTo(Duration.ofSeconds(65 + 3600));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(config("requireApproval", List.of()))))
        .isEqualTo(Duration.ofSeconds(65));
  }

  @Test
  void allowedTools_continueMode_emitsFailure() {
    StepVerifier.create(
            plugin.process(
                Flux.just(input()),
                NodeConfig.of(
                    config("allowedTools", List.of("search"), "failureMode", "CONTINUE"))))
        .assertNext(out -> assertThat(out.metadata()).containsEntry("mcpSuccess", false))
        .verifyComplete();
  }

  @Test
  void allowedTools_isValidated() {
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("allowedTools", "weather"))))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(config("allowedTools", List.of("a", " ")))))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("allowedTools", List.of(5)))))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(config("allowedTools", List.of("a", "b")))))
        .verifyComplete();
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("allowedTools", List.of()))))
        .verifyComplete();
  }

  @Test
  void metadataDescribesPlugin() {
    assertThat(plugin.getType()).isEqualTo("MCP_TOOL_CALL");
    assertThat(plugin.describe().usagePattern()).contains("url", "tool");
    assertThat(plugin.describe().uiDesign()).isPresent();
  }

  @Test
  void process_callsToolWithPayloadAsArgumentsAndIdempotencyMeta() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    final Message<?> msg = input();
    StepVerifier.create(plugin.process(Flux.just(msg), NodeConfig.of(config())))
        .assertNext(out -> {
          assertThat((Map<String, Object>) out.payload()).containsEntry("text", "sunny");
          assertThat(out.metadata()).containsEntry("mcpSuccess", true);
          assertThat(out.sourcePort()).isEqualTo("default");
        })
        .verifyComplete();
    final ArgumentCaptor<McpCallSpec> spec = ArgumentCaptor.forClass(McpCallSpec.class);
    verify(gateway).call(spec.capture(), any());
    assertThat(spec.getValue().arguments()).containsEntry("city", "Pune");
    assertThat(spec.getValue().meta()).containsEntry("yukta/messageId", msg.id());
    verify(reporter).increment("unknown", "mcp_tool_call", "SUCCESS");
  }

  @Test
  void process_authTokenBecomesBearerHeader() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    plugin.process(Flux.just(input()), NodeConfig.of(config("authToken", "tok"))).blockLast();
    final ArgumentCaptor<McpCallSpec> spec = ArgumentCaptor.forClass(McpCallSpec.class);
    verify(gateway).call(spec.capture(), any());
    assertThat(spec.getValue().headers()).containsEntry("Authorization", "Bearer tok");
  }

  @Test
  void process_argumentsExpressionIsEvaluated() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    plugin.process(Flux.just(input()), NodeConfig.of(config("arguments", "payload"))).blockLast();
    final ArgumentCaptor<McpCallSpec> spec = ArgumentCaptor.forClass(McpCallSpec.class);
    verify(gateway).call(spec.capture(), any());
    assertThat(spec.getValue().arguments()).containsEntry("city", "Pune");
  }

  @Test
  void process_toolErrorFailsNodeByDefault() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(bad()));
    StepVerifier.create(plugin.process(Flux.just(input()), NodeConfig.of(config())))
        .verifyError(WorkflowExecutionException.class);
  }

  @Test
  void process_continueRoutesFailurePort() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(bad()));
    final Map<String, Object> config = config("failureMode", "CONTINUE", "routeByStatus", true);
    StepVerifier.create(plugin.process(Flux.just(input()), NodeConfig.of(config)))
        .assertNext(out -> assertThat(out.sourcePort()).isEqualTo("failure"))
        .verifyComplete();
    assertThat(plugin.getOutputPorts(NodeConfig.of(config))).containsExactly("success", "failure");
  }

  @Test
  void process_transportErrorBecomesFailureWhenContinue() {
    when(gateway.call(any(), any())).thenReturn(Mono.error(new IllegalStateException("down")));
    StepVerifier.create(
            plugin.process(Flux.just(input()), NodeConfig.of(config("failureMode", "CONTINUE"))))
        .assertNext(out -> assertThat(out.metadata()).containsEntry("mcpSuccess", false))
        .verifyComplete();
  }

  @Test
  void process_resultKeyCopiesTextToMetadata() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    StepVerifier.create(
            plugin.process(Flux.just(input()), NodeConfig.of(config("resultKey", "observation"))))
        .assertNext(out -> assertThat(out.metadata()).containsEntry("observation", "sunny"))
        .verifyComplete();
  }

  @Test
  void process_passesHeartbeatFromReactorContext() {
    final AtomicInteger beats = new AtomicInteger();
    when(gateway.call(any(), any()))
        .thenAnswer(inv -> {
          ((Runnable) inv.getArgument(1)).run();
          return Mono.just(success());
        });
    StepVerifier.create(
            plugin
                .process(Flux.just(input()), NodeConfig.of(config()))
                .contextWrite(
                    Context.of(WorkflowContext.HEARTBEAT_KEY, (Runnable) beats::incrementAndGet)))
        .expectNextCount(1)
        .verifyComplete();
    assertThat(beats).hasValue(1);
  }

  @Test
  void process_cancelPropagatesToGateway() {
    final var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
    when(gateway.call(any(), any()))
        .thenReturn(Mono.<McpCallResult>never().doOnCancel(() -> cancelled.set(true)));
    StepVerifier.create(plugin.process(Flux.just(input()), NodeConfig.of(config())))
        .expectSubscription()
        .thenAwait(Duration.ofMillis(50))
        .thenCancel()
        .verify();
    assertThat(cancelled).isTrue();
  }

  @Test
  void timeout_acceptsNumbersAndNumericStrings() {
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(config()))).isEqualTo(Duration.ofSeconds(65));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(config("timeout", 10))))
        .isEqualTo(Duration.ofSeconds(15));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(config("timeout", "20"))))
        .isEqualTo(Duration.ofSeconds(25));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(config("timeout", "${x}"))))
        .isEqualTo(Duration.ofSeconds(65));
  }

  @Test
  void validateConfig_rejectsBadConfig() {
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config()))).verifyComplete();
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(Map.of("tool", "t"))))
        .verifyError(IllegalArgumentException.class);
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("url", "ftp://x"))))
        .verifyError(IllegalArgumentException.class);
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("timeout", 0))))
        .verifyError(IllegalArgumentException.class);
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("routeByStatus", true))))
        .verifyError(IllegalArgumentException.class);
  }

  @Test
  void validateInContext_routeByStatusRejectsOtherPorts() {
    final Map<String, Object> config = config("failureMode", "CONTINUE", "routeByStatus", true);
    final var good =
        new WorkflowContext(
            "n", List.of(new WorkflowContext.WorkflowEdge("n", "a", "success")), List.of());
    final var bad =
        new WorkflowContext(
            "n", List.of(new WorkflowContext.WorkflowEdge("n", "a", "default")), List.of());
    StepVerifier.create(plugin.validateInContext(good, NodeConfig.of(config))).verifyComplete();
    StepVerifier.create(plugin.validateInContext(bad, NodeConfig.of(config)))
        .verifyError(IllegalArgumentException.class);
  }

  @Test
  void onControlSignal_resetDropsSessions() {
    StepVerifier.create(plugin.onControlSignal(DefaultMessage.create(UUID.randomUUID(), "reset")))
        .verifyComplete();
    verify(gateway).reset();
  }

  @Test
  void defaults_noRouteMeansSingleDefaultPortAndNoContextConstraint() {
    assertThat(plugin.getOutputPorts(NodeConfig.of(config()))).containsExactly("default");
    final var anyPort =
        new WorkflowContext(
            "n", List.of(new WorkflowContext.WorkflowEdge("n", "a", "whatever")), List.of());
    StepVerifier.create(plugin.validateInContext(anyPort, NodeConfig.of(config())))
        .verifyComplete();
    final var blankPort =
        new WorkflowContext(
            "n", List.of(new WorkflowContext.WorkflowEdge("n", "a", null)), List.of());
    StepVerifier.create(
            plugin.validateInContext(
                blankPort, NodeConfig.of(config("failureMode", "CONTINUE", "routeByStatus", true))))
        .verifyComplete();
  }

  @Test
  void prepare_warmsExpressionsOnlyForStrings() {
    StepVerifier.create(plugin.prepare(NodeConfig.of(config("arguments", "payload"))))
        .verifyComplete();
    StepVerifier.create(plugin.prepare(NodeConfig.of(config("arguments", Map.of("a", "b")))))
        .verifyComplete();
    StepVerifier.create(plugin.prepare(NodeConfig.of(config()))).verifyComplete();
  }

  @Test
  void process_argumentsMapIsResolvedAndHeadersPassed() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    plugin
        .process(
            Flux.just(input()),
            NodeConfig.of(
                config(
                    "arguments", Map.of("q", "x"), "headers", Map.of("X-A", "1"), "timeout", "7")))
        .blockLast();
    final ArgumentCaptor<McpCallSpec> spec = ArgumentCaptor.forClass(McpCallSpec.class);
    verify(gateway).call(spec.capture(), any());
    assertThat(spec.getValue().arguments()).containsEntry("q", "x");
    assertThat(spec.getValue().headers()).containsEntry("X-A", "1");
    assertThat(spec.getValue().timeout()).isEqualTo(Duration.ofSeconds(7));
  }

  @Test
  void process_nonMapPayloadBecomesInputArgument() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    plugin
        .process(
            Flux.just((Message<?>) DefaultMessage.create(UUID.randomUUID(), "hi")),
            NodeConfig.of(config()))
        .blockLast();
    final ArgumentCaptor<McpCallSpec> spec = ArgumentCaptor.forClass(McpCallSpec.class);
    verify(gateway).call(spec.capture(), any());
    assertThat(spec.getValue().arguments()).containsEntry("input", "hi");
  }

  @Test
  void process_attemptHeaderIsForwarded() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    final Message<?> retry = input().withHeader("attempt", 2);
    plugin.process(Flux.just(retry), NodeConfig.of(config())).blockLast();
    final ArgumentCaptor<McpCallSpec> spec = ArgumentCaptor.forClass(McpCallSpec.class);
    verify(gateway).call(spec.capture(), any());
    assertThat(spec.getValue().meta()).containsEntry("yukta/attempt", 2);
  }

  @Test
  void process_badArgumentsOrTimeoutFail() {
    StepVerifier.create(
            plugin.process(Flux.just(input()), NodeConfig.of(config("arguments", "'text'"))))
        .verifyError(IllegalArgumentException.class);
    StepVerifier.create(plugin.process(Flux.just(input()), NodeConfig.of(config("timeout", "0"))))
        .verifyError(IllegalArgumentException.class);
  }

  @Test
  void process_hardTransportErrorPropagatesByDefault() {
    when(gateway.call(any(), any())).thenReturn(Mono.error(new IllegalStateException("down")));
    StepVerifier.create(plugin.process(Flux.just(input()), NodeConfig.of(config())))
        .verifyError(IllegalStateException.class);
  }

  @Test
  void process_recordsTimerAndDefaultReporterWhenAvailable() {
    final ObjectProvider<PluginMetricsReporter> reporters = mock(ObjectProvider.class);
    when(reporters.getIfAvailable(any()))
        .thenAnswer(inv -> ((java.util.function.Supplier<?>) inv.getArgument(0)).get());
    final ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters =
        mock(ObjectProvider.class);
    final var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    when(meters.getIfAvailable()).thenReturn(registry);
    final var metered =
        new McpToolCallPlugin(gateway, resolver, reporters, meters, mock(ObjectProvider.class));
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    metered.process(Flux.just(input()), NodeConfig.of(config())).blockLast();
    assertThat(registry.find("yukta.mcp.call").tag("tool", "weather").timer()).isNotNull();
  }

  @Test
  void validateConfig_coversUrlRules() {
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("url", "${payload.url}"))))
        .verifyComplete();
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(
                    config("timeout", 5, "failureMode", "CONTINUE", "routeByStatus", true))))
        .verifyComplete();
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("url", "no-scheme"))))
        .verifyError(IllegalArgumentException.class);
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("failureMode", "bogus"))))
        .verifyError(IllegalArgumentException.class);
  }

  @Test
  void onControlSignal_ignoresOtherCommands() {
    StepVerifier.create(plugin.onControlSignal(DefaultMessage.create(UUID.randomUUID(), "other")))
        .verifyComplete();
    verify(gateway, org.mockito.Mockito.never()).reset();
  }

  @Test
  void edgeCases_coverRemainingBranches() {
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(config("timeout", 0))))
        .isEqualTo(Duration.ofSeconds(65));
    final Map<String, Object> routed = config("failureMode", "CONTINUE", "routeByStatus", true);
    final var ports =
        new WorkflowContext(
            "n",
            List.of(
                new WorkflowContext.WorkflowEdge("n", "a", ""),
                new WorkflowContext.WorkflowEdge("n", "b", "error")),
            List.of());
    StepVerifier.create(plugin.validateInContext(ports, NodeConfig.of(routed))).verifyComplete();
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    StepVerifier.create(
            plugin.process(
                Flux.just(input()),
                NodeConfig.of(
                    config("resultKey", " ", "routeByStatus", true, "failureMode", "CONTINUE"))))
        .assertNext(out -> assertThat(out.sourcePort()).isEqualTo("success"))
        .verifyComplete();
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(Map.of("url", "http://x"))))
        .verifyError(IllegalArgumentException.class);
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("url", "https://x"))))
        .verifyComplete();
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("url", 5)))).verifyComplete();
  }

  @Test
  void budget_refusesCallsPastMaxCalls_andHardStopEndsTheRun() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    final Map<String, Object> soft = config("budget", Map.of("maxCalls", 1, "agent", "a-soft"));
    final Map<String, Object> hard =
        config(
            "budget",
            Map.of("maxCalls", 1, "agent", "a-hard", "hardStop", true),
            "failureMode",
            "CONTINUE");

    for (final Map<String, Object> cfg : List.of(soft, hard)) {
      StepVerifier.create(
              plugin
                  .process(Flux.just(input()), NodeConfig.of(cfg))
                  .contextWrite(Context.of("executionId", "run-budget")))
          .expectNextCount(1)
          .verifyComplete();
    }
    StepVerifier.create(
            plugin
                .process(Flux.just(input()), NodeConfig.of(soft))
                .contextWrite(Context.of("executionId", "run-budget")))
        .verifyErrorSatisfies(e ->
            assertThat(e)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("call budget"));
    StepVerifier.create(
            plugin
                .process(Flux.just(input()), NodeConfig.of(hard))
                .contextWrite(Context.of("executionId", "run-budget")))
        .verifyErrorSatisfies(e ->
            assertThat(com.infenia.yukta.plugin.exception.RunAbortedException.isAbort(e)).isTrue());
    verify(gateway, org.mockito.Mockito.times(2)).call(any(), any());
  }

  @Test
  void budget_isValidated() {
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(config("budget", Map.of("maxTokens", 5)))))
        .expectErrorMessage("budget of MCP_TOOL_CALL supports maxCalls, agent, hardStop")
        .verify();
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(config("budget", Map.of("maxCost", 5)))))
        .expectErrorMessage("budget of MCP_TOOL_CALL supports maxCalls, agent, hardStop")
        .verify();
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(config("budget", Map.of("maxCalls", 3)))))
        .verifyComplete();
  }

  @Test
  void budget_mustBeMap() {
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config("budget", "lots"))))
        .expectErrorMessage("budget must be a map")
        .verify();
  }

  @Test
  void budget_withoutAnAgent_countsTheWholeRun_andRefusesLaterCallsOfAnyNode() {
    when(gateway.call(any(), any())).thenReturn(Mono.just(success()));
    final Map<String, Object> cfg = config("budget", Map.of("maxCalls", 1));

    StepVerifier.create(
            plugin
                .process(Flux.just(input()), NodeConfig.of(cfg))
                .contextWrite(Context.of("executionId", "run-whole")))
        .expectNextCount(1)
        .verifyComplete();
    StepVerifier.create(
            plugin
                .process(Flux.just(input()), NodeConfig.of(cfg))
                .contextWrite(Context.of("executionId", "run-whole")))
        .verifyError(IllegalStateException.class);
  }

  @Test
  void askForInput_isNeitherHeldForApprovalNorRefusedByAllowedTools() {
    when(inputGateway.ask(any())).thenReturn(Mono.just(answer("yes", null)));
    StepVerifier.create(
            plugin
                .process(
                    Flux.just(input()),
                    NodeConfig.of(
                        config(
                            "tool",
                            "ask_for_input",
                            "allowAskInput",
                            true,
                            "allowedTools",
                            List.of("weather"),
                            "requireApproval",
                            List.of("*"),
                            "arguments",
                            Map.of("prompt", "Proceed?"))))
                .contextWrite(NODE))
        .expectNextCount(1)
        .verifyComplete();
    // one question, the tool's own; no approval was asked first
    verify(inputGateway, org.mockito.Mockito.times(1)).ask(any());
  }

  @Test
  void requireApproval_rejectWithoutTextSaysSo() {
    when(inputGateway.ask(any())).thenReturn(Mono.just(answer("reject", null)));
    StepVerifier.create(
            plugin
                .process(Flux.just(input()), NodeConfig.of(config("requireApproval", List.of("*"))))
                .contextWrite(NODE))
        .verifyErrorSatisfies(
            e -> assertThat(e).hasMessageEndingWith("Tool 'weather' was rejected: "));
  }

  @Test
  void tierAndRestriction() {
    assertThat(plugin.getTier()).isEqualTo(com.infenia.yukta.plugin.core.PluginTier.SPECIFIC);
    assertThat(plugin.isRestricted()).isEqualTo(true);
  }

  @Test
  void toolFromMessageWithoutGuardIsReported() {
    final Map<String, Object> open = Map.of("tool", "${payload.tool}");
    assertThat(McpToolCallPlugin.unguarded(open)).isTrue();
    assertThat(
            McpToolCallPlugin.unguarded(
                Map.of("tool", "${t}", "allowedTools", List.of(), "requireApproval", List.of())))
        .isTrue();
    assertThat(McpToolCallPlugin.unguarded(Map.of("tool", "echo"))).isFalse();
    assertThat(McpToolCallPlugin.unguarded(Map.of("tool", "${t}", "allowedTools", List.of("a"))))
        .isFalse();
    assertThat(McpToolCallPlugin.unguarded(Map.of("tool", "${t}", "requireApproval", List.of("*"))))
        .isFalse();
  }
}
