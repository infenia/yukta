// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.PluginLogSink;
import com.infenia.yukta.plugin.core.PluginMetricsReporter;
import com.infenia.yukta.plugin.core.WorkflowContext;
import com.infenia.yukta.plugin.exception.WorkflowExecutionException;
import com.infenia.yukta.plugin.util.VariableResolver;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.util.context.Context;
import tools.jackson.databind.ObjectMapper;

@SuppressWarnings({
  "PMD.CyclomaticComplexity",
  "PMD.TooManyMethods",
  "PMD.ExcessiveImports",
  "PMD.TooManyStaticImports",
  "PMD.LinguisticNaming",
  "PMD.AvoidDuplicateLiterals",
  "PMD.UseConcurrentHashMap",
  "unchecked"
})
@NoArgsConstructor
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@ExpectedErrorLog("ERROR com.infenia.yukta.plugin.process.ProcessExecutorPlugin - ")
class ProcessExecutorPluginTest {

  private ProcessExecutorPlugin plugin;
  @Mock private ProcessExecutorGateway gateway;
  @Mock private VariableResolver resolver;

  @BeforeEach
  void setUp() {
    plugin = new ProcessExecutorPlugin(gateway, resolver);
    // like the real resolver: a value is dynamic when it uses ${...}
    when(resolver.isStatic(any()))
        .thenAnswer(invocation ->
            !(invocation.getArgument(0) instanceof final String text && text.contains("${")));
    // Generic resolver mock to handle all variable resolutions by returning the input
    when(resolver.resolve(any(), any()))
        .thenAnswer(invocation -> {
          final Object arg = invocation.getArgument(0);
          return Mono.justOrEmpty(arg);
        });
  }

  private static ProcessExecutionResult successResult(final String... stdoutLines) {
    return ProcessExecutionResult.of(0, List.of(stdoutLines), null, 5L, false, false);
  }

  private static ProcessExecutionResult failedResult(final int exitCode, final String... stdout) {
    return ProcessExecutionResult.of(exitCode, List.of(stdout), null, 5L, false, false);
  }

  private static ProcessExecutionResult timedOutResult() {
    return ProcessExecutionResult.of(
        ProcessExecutionResult.TIMEOUT_EXIT_CODE, null, null, 1000L, true, false);
  }

  private void gatewayReturns(final ProcessExecutionResult result) {
    when(gateway.executeForResult(any(), any())).thenReturn(Mono.just(result));
  }

  private static Message<?> message(final Object payload) {
    return DefaultMessage.create(UUID.randomUUID(), payload);
  }

  @Test
  void process_withLogSinkInContext_passesTheSinkToTheGateway() {
    final PluginLogSink sink = (stream, line, level) -> {};
    when(gateway.executeForResult(any(), any())).thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(
            plugin
                .process(
                    Flux.just(message("in")),
                    NodeConfig.of(Map.of("command", List.of("echo", "ok"))))
                .contextWrite(Context.of(WorkflowContext.LOG_SINK_KEY, sink)))
        .expectNextCount(1)
        .verifyComplete();

    verify(gateway).executeForResult(any(), eq(sink));
  }

  @Test
  void process_exportsTheIdsOfTheRun_andTheWorkflowsOwnEntryWins() {
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(
            plugin
                .process(
                    Flux.just(message("in")),
                    NodeConfig.of(
                        Map.of(
                            "command",
                            List.of("echo"),
                            "env",
                            Map.of("YUKTA_SESSION_ID", "mine", "OTHER", "x"))))
                .contextWrite(Context.of("executionId", "e-1", "sessionId", "s-1")))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().env())
        .containsEntry("YUKTA_EXECUTION_ID", "e-1")
        .containsEntry("YUKTA_SESSION_ID", "mine")
        .containsEntry("OTHER", "x");
  }

  @Test
  void process_withoutRunContext_addsNoIds() {
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(
            plugin.process(
                Flux.just(message("in")), NodeConfig.of(Map.of("command", List.of("echo")))))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().env())
        .doesNotContainKeys("YUKTA_EXECUTION_ID", "YUKTA_SESSION_ID");
  }

  /** Runs {@code count} messages through the plugin and returns the most calls seen at once. */
  private int peakConcurrency(final Map<String, Object> config, final int count) {
    final AtomicInteger inFlight = new AtomicInteger();
    final AtomicInteger peak = new AtomicInteger();
    when(gateway.executeForResult(any(), any()))
        .thenAnswer(invocation ->
            Mono.defer(() -> {
              peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
              return Mono.just(successResult("ok"))
                  .delayElement(Duration.ofMillis(20))
                  .doOnTerminate(inFlight::decrementAndGet);
            }));
    StepVerifier.create(
            plugin.process(
                Flux.range(0, count).map(ProcessExecutorPluginTest::message),
                NodeConfig.of(config)))
        .expectNextCount(count)
        .verifyComplete();
    return peak.get();
  }

  @Test
  void process_handlesAtMostTheConfiguredNumberOfMessagesAtOnce() {
    assertThat(peakConcurrency(Map.of("command", List.of("echo", "ok"), "concurrency", 2), 20))
        .isEqualTo(2);
  }

  @Test
  void process_withoutConcurrencyStartsFewProcessesAtOnce() {
    assertThat(peakConcurrency(Map.of("command", List.of("echo", "ok")), 40))
        .as("default concurrency of a node that forks processes")
        .isLessThanOrEqualTo(4)
        .isGreaterThan(1);
  }

  @Test
  void validateConfig_rejectsNonPositiveConcurrency() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(Map.of("command", List.of("echo", "ok"), "concurrency", 0))))
        .expectErrorMessage("concurrency must be a positive whole number, got: 0")
        .verify();
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void process_useShell_quotesOnlyTheElementsThatUseVariables() {
    when(resolver.resolve(eq("${payload.query}"), any())).thenReturn(Mono.just("x; rm -rf /"));
    final Map<String, Object> config = new HashMap<>();
    config.put("command", List.of("grep", "-c", "${payload.query}", "|", "wc -l"));
    config.put("useShell", true);
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("1")));

    StepVerifier.create(plugin.process(Flux.just(message("in")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().command())
        .containsExactly("grep", "-c", "'x; rm -rf /'", "|", "wc -l");
  }

  @Test
  void process_withoutUseShell_variablesAreNotQuoted() {
    when(resolver.resolve(eq("${payload.q}"), any())).thenReturn(Mono.just("a b"));
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("a b")));

    StepVerifier.create(
            plugin.process(
                Flux.just(message("in")),
                NodeConfig.of(Map.of("command", List.of("echo", "${payload.q}")))))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().command()).containsExactly("echo", "a b");
  }

  @Test
  void useShell_numberIsNotAnAnswer() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(Map.of("command", List.of("echo", "hi"), "useShell", 1))))
        .expectErrorMessage("useShell must be true or false, not an expression")
        .verify();
  }

  @Test
  void useShell_mayBeWrittenAsTrueOrFalseText() {
    for (final String text : List.of("true", "FALSE")) {
      StepVerifier.create(
              plugin.validateConfig(
                  NodeConfig.of(Map.of("command", List.of("echo", "hi"), "useShell", text))))
          .verifyComplete();
    }
  }

  @Test
  void useShell_cannotBeVariableExpression() {
    final Map<String, Object> config =
        Map.of("command", List.of("echo", "hi"), "useShell", "${payload.shell}");

    StepVerifier.create(plugin.validateConfig(NodeConfig.of(config)))
        .expectErrorMessage("useShell must be true or false, not an expression")
        .verify();
    StepVerifier.create(plugin.process(Flux.just(message("in")), NodeConfig.of(config)))
        .expectErrorMessage("useShell must be true or false, not an expression")
        .verify();
  }

  // --- plugin identity ---

  @Test
  void testGetType() {
    assertThat(plugin.getType()).isEqualTo("PROCESS_EXECUTOR");
  }

  @Test
  void testGetDescription() {
    assertThat(plugin.describe().description()).isNotEmpty();
  }

  @Test
  void getUsagePattern_documentsAllConfigurationKeys() {
    assertThat(plugin.describe().usagePattern())
        .contains("REQUIRED")
        .contains("command")
        .contains("workingDir")
        .contains("timeout")
        .contains("outputFormat")
        .contains("failureMode")
        .contains("captureStderr")
        .contains("includeOutput")
        .contains("includeInput")
        .contains("maxOutputLines")
        .contains("maxOutputBytes")
        .contains("routeByExitCode")
        .contains("metadataFrom");
  }

  private Map<String, Object> liftedFrom(final String stdout, final Object metadataFrom) {
    gatewayReturns(successResult(stdout));
    final Message<?> out =
        Objects.requireNonNull(
            plugin
                .process(
                    Flux.just(message("x")),
                    NodeConfig.of(Map.of("command", List.of("true"), "metadataFrom", metadataFrom)))
                .blockLast());
    return (Map<String, Object>) out.metadata().get(Message.NODE_METADATA_KEY);
  }

  @Test
  void metadataFrom_liftsPresentPathsAndSkipsMissingOnes() {
    assertThat(
            liftedFrom(
                "{\"total_cost_usd\": 0.25, \"usage\": {\"output_tokens\": 7}}",
                Map.of("cost", "total_cost_usd", "tokens", "usage.output_tokens", "x", "a.b")))
        .containsOnly(Map.entry("cost", 0.25), Map.entry("tokens", 7));
  }

  @Test
  void metadataFrom_withNonJsonStdout_addsNothing() {
    assertThat(liftedFrom("not json", Map.of("cost", "total_cost_usd"))).isNull();
  }

  @Test
  void metadataFrom_withBlankOrNullValues_addsNothing() {
    assertThat(liftedFrom("  ", Map.of("cost", "total_cost_usd"))).isNull();
    gatewayReturns(ProcessExecutionResult.of(0, null, null, 5L, false, false));
    final Message<?> noOutput =
        Objects.requireNonNull(
            plugin
                .process(
                    Flux.just(message("x")),
                    NodeConfig.of(
                        Map.of("command", List.of("true"), "metadataFrom", Map.of("cost", "c"))))
                .blockLast());
    assertThat(noOutput.metadata()).doesNotContainKey(Message.NODE_METADATA_KEY);
    assertThat(liftedFrom("{\"total_cost_usd\": null}", Map.of("cost", "total_cost_usd"))).isNull();
  }

  @Test
  void validateConfig_rejectsMetadataFromThatIsNotMap() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(Map.of("command", List.of("true"), "metadataFrom", "cost"))))
        .expectErrorMessage("metadataFrom must be a map of key to path")
        .verify();
  }

  @Test
  void testAutoConfiguration() {
    final ProcessExecutorAutoConfiguration autoConfig = new ProcessExecutorAutoConfiguration();
    assertThat(autoConfig.processExecutorPlugin(gateway, resolver)).isNotNull();
  }

  // --- structured output (default) ---

  @Test
  void process_success_emitsStructuredPayloadWithRealExitCode() {
    final Map<String, Object> config = Map.of("command", List.of("echo", "hello"));
    gatewayReturns(successResult("hello"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> {
          final Map<String, Object> payload = (Map<String, Object>) msg.payload();
          assertThat(payload)
              .containsEntry("exitCode", 0)
              .containsEntry("success", true)
              .containsEntry("timedOut", false)
              .containsEntry("durationMillis", 5L)
              .containsEntry("outputTruncated", false)
              .containsEntry("stdout", "hello")
              .containsEntry("stderr", "")
              .doesNotContainKey("input");
          assertThat(msg.metadata().get("exitCode")).isEqualTo(0);
        })
        .verifyComplete();
  }

  @Test
  void process_explicitStructuredFormatWithoutOutput_omitsStdoutKeys() {
    final Map<String, Object> config =
        Map.of("command", List.of("echo"), "outputFormat", "STRUCTURED", "includeOutput", false);
    gatewayReturns(successResult("hello"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> {
          final Map<String, Object> payload = (Map<String, Object>) msg.payload();
          assertThat(payload).doesNotContainKey("stdout").doesNotContainKey("stderr");
        })
        .verifyComplete();
  }

  @Test
  void process_includeInput_embedsOriginalPayload() {
    final Map<String, Object> config = Map.of("command", List.of("echo"), "includeInput", true);
    gatewayReturns(successResult("out"));

    StepVerifier.create(plugin.process(Flux.just(message("original-data")), NodeConfig.of(config)))
        .assertNext(msg -> {
          final Map<String, Object> payload = (Map<String, Object>) msg.payload();
          assertThat(payload).containsEntry("input", "original-data");
        })
        .verifyComplete();
  }

  @Test
  void process_reports_addFailuresFromTheFilesWrittenDuringTheRun(@TempDir final Path dir)
      throws IOException {
    Files.writeString(
        dir.resolve("TEST-a.xml"),
        "<testsuite><testcase classname=\"p.T\" name=\"bad\"><failure"
            + " message=\"nope\"/></testcase></testsuite>");
    final Map<String, Object> config =
        Map.of(
            "command",
            List.of("true"),
            "workingDir",
            dir.toString(),
            "reports",
            List.of(Map.of("format", "junit", "glob", "TEST-*.xml")));
    gatewayReturns(successResult("out"));

    StepVerifier.create(plugin.process(Flux.just(message("x")), NodeConfig.of(config)))
        .assertNext(msg -> {
          final Map<String, Object> payload = (Map<String, Object>) msg.payload();
          assertThat(payload).containsEntry("totalFailures", 1);
          assertThat((List<?>) payload.get("failures")).hasSize(1);
        })
        .verifyComplete();
  }

  @Test
  void process_reportsWithoutWorkingDir_lookInTheCurrentDirectory() {
    final Map<String, Object> config =
        Map.of(
            "command",
            List.of("true"),
            "reports",
            List.of(Map.of("format", "junit", "glob", "no-such-report-*.xml")));
    gatewayReturns(successResult("out"));

    StepVerifier.create(plugin.process(Flux.just(message("x")), NodeConfig.of(config)))
        .assertNext(msg ->
            assertThat((Map<String, Object>) msg.payload()).containsEntry("totalFailures", 0))
        .verifyComplete();
  }

  @Test
  void process_withoutReports_hasNoFailuresKey() {
    gatewayReturns(successResult("out"));

    StepVerifier.create(
            plugin.process(
                Flux.just(message("x")), NodeConfig.of(Map.of("command", List.of("true")))))
        .assertNext(
            msg -> assertThat((Map<String, Object>) msg.payload()).doesNotContainKey("failures"))
        .verifyComplete();
  }

  @Test
  void validateConfig_rejectsBadReports() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(Map.of("command", List.of("true"), "reports", "junit"))))
        .expectErrorMessage("reports must be a list of {format, glob}")
        .verify();
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(
                    Map.of(
                        "command",
                        List.of("true"),
                        "reports",
                        List.of(Map.of("format", "tap", "glob", "x"))))))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void process_success_preservesOriginalMetadataAndAddsExitCode() {
    final Map<String, Object> originalMetadata = new HashMap<>();
    originalMetadata.put("traceId", "123");
    originalMetadata.put("sessionId", "456");
    final Message<?> input = message("payload").withMetadata(originalMetadata);
    gatewayReturns(successResult("hello"));

    StepVerifier.create(
            plugin.process(
                Flux.just(input), NodeConfig.of(Map.of("command", List.of("echo", "hello")))))
        .assertNext(msg -> {
          assertThat(msg.metadata().get("exitCode")).isEqualTo(0);
          assertThat(msg.metadata().get("traceId")).isEqualTo("123");
          assertThat(msg.metadata().get("sessionId")).isEqualTo("456");
        })
        .verifyComplete();
  }

  // --- failure modes ---

  @Test
  void process_nonZeroExitWithDefaultErrorMode_failsWithExitCodeAndOutput() {
    final Map<String, Object> config = Map.of("command", List.of("false"));
    gatewayReturns(failedResult(3, "boom"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .verifyErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(WorkflowExecutionException.class);
          assertThat(error.getMessage()).contains("exit code 3").contains("boom");
        });
  }

  @Test
  void process_failureMessage_keepsOnlyTheEndOfLongOutput() {
    final String[] lines =
        java.util.stream.IntStream.range(0, 5_000)
            .mapToObj(i -> "line " + i)
            .toArray(String[]::new);
    gatewayReturns(failedResult(1, lines));

    StepVerifier.create(
            plugin.process(
                Flux.just(message("input")), NodeConfig.of(Map.of("command", List.of("x")))))
        .verifyErrorSatisfies(error ->
            assertThat(error.getMessage())
                .contains("line 4999")
                .contains("line 4950")
                .doesNotContain("line 4949\n")
                .contains("characters cut")
                .hasSizeLessThan(9_000));
  }

  @Test
  void process_failureMessage_cutsVeryLongSingleLine() {
    gatewayReturns(failedResult(1, "x".repeat(100_000) + "END"));

    StepVerifier.create(
            plugin.process(
                Flux.just(message("input")), NodeConfig.of(Map.of("command", List.of("x")))))
        .verifyErrorSatisfies(
            error -> assertThat(error.getMessage()).endsWith("END").hasSizeLessThan(9_000));
  }

  @Test
  void process_failureMessage_saysHowManyCharactersWereCut() {
    gatewayReturns(failedResult(1, "x".repeat(100_000) + "END"));

    StepVerifier.create(
            plugin.process(
                Flux.just(message("input")), NodeConfig.of(Map.of("command", List.of("x")))))
        .verifyErrorSatisfies(
            error -> assertThat(error.getMessage()).contains("[... 91811 characters cut ...]"));
  }

  @Test
  void process_useShellWrittenAsText_reachesTheSpec() {
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    for (final String text : List.of("true", "false")) {
      StepVerifier.create(
              plugin.process(
                  Flux.just(message("test")),
                  NodeConfig.of(Map.of("command", List.of("echo", "hi"), "useShell", text))))
          .expectNextCount(1)
          .verifyComplete();
    }

    assertThat(specCaptor.getAllValues())
        .extracting(ProcessExecutionSpec::useShell)
        .containsExactly(true, false);
  }

  @Test
  void process_nonZeroExitWithCapturedStderr_errorMessageIncludesStderr() {
    final Map<String, Object> config =
        Map.of("command", List.of("false"), "failureMode", "ERROR", "captureStderr", true);
    when(gateway.executeForResult(any(), any()))
        .thenReturn(
            Mono.just(
                ProcessExecutionResult.of(
                    2, List.of("out"), List.of("something went wrong"), 0L, false, false)));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .verifyErrorSatisfies(error ->
            assertThat(error.getMessage())
                .contains("exit code 2")
                .contains("--- Stderr ---")
                .contains("something went wrong"));
  }

  @Test
  void process_timeoutWithErrorMode_failsWithTimeoutMessage() {
    final Map<String, Object> config = Map.of("command", List.of("sleep", "99"), "timeout", 1);
    gatewayReturns(timedOutResult());

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .verifyErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(WorkflowExecutionException.class);
          assertThat(error.getMessage()).contains("timed out after 1s");
        });
  }

  @Test
  void process_nonZeroExitWithContinueMode_emitsResultWithRealExitCode() {
    final Map<String, Object> config =
        Map.of("command", List.of("false"), "failureMode", "continue");
    gatewayReturns(failedResult(3, "boom"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> {
          final Map<String, Object> payload = (Map<String, Object>) msg.payload();
          assertThat(payload)
              .containsEntry("exitCode", 3)
              .containsEntry("success", false)
              .containsEntry("stdout", "boom");
          assertThat(msg.metadata().get("exitCode")).isEqualTo(3);
        })
        .verifyComplete();
  }

  @Test
  void process_timeoutWithContinueMode_emitsTimedOutResult() {
    final Map<String, Object> config =
        Map.of("command", List.of("sleep", "99"), "failureMode", "CONTINUE");
    gatewayReturns(timedOutResult());

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> {
          final Map<String, Object> payload = (Map<String, Object>) msg.payload();
          assertThat(payload).containsEntry("timedOut", true).containsEntry("success", false);
          assertThat(msg.metadata().get("exitCode"))
              .isEqualTo(ProcessExecutionResult.TIMEOUT_EXIT_CODE);
        })
        .verifyComplete();
  }

  // --- raw and passthrough formats ---

  @Test
  void process_rawFormat_payloadIsStdoutString() {
    final Map<String, Object> config = Map.of("command", List.of("echo"), "outputFormat", "RAW");
    gatewayReturns(successResult("line1", "line2"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> assertThat(msg.payload()).isEqualTo("line1\nline2"))
        .verifyComplete();
  }

  @Test
  void process_passthroughFormat_forwardsOriginalPayload() {
    final Map<String, Object> config =
        Map.of("command", List.of("echo"), "outputFormat", "passthrough");
    gatewayReturns(successResult("ignored"));

    StepVerifier.create(plugin.process(Flux.just(message("original")), NodeConfig.of(config)))
        .assertNext(msg -> {
          assertThat(msg.payload()).isEqualTo("original");
          assertThat(msg.metadata().get("exitCode")).isEqualTo(0);
        })
        .verifyComplete();
  }

  @Test
  void process_formatIndicatorFollowsTheOutputFormat() {
    gatewayReturns(successResult("{}"));
    final Map<String, String> expected =
        Map.of("RAW", "text/plain", "STRUCTURED", "text/plain", "JSON", "application/json");
    expected.forEach((format, type) ->
        StepVerifier.create(
                plugin.process(
                    Flux.just(message("in")),
                    NodeConfig.of(Map.of("command", List.of("echo"), "outputFormat", format))))
            .assertNext(msg -> assertThat(msg.contentType()).as(format).isEqualTo(type))
            .verifyComplete());
    StepVerifier.create(
            plugin.process(
                Flux.just(message("in").withContentType("text/csv")),
                NodeConfig.of(Map.of("command", List.of("echo"), "outputFormat", "PASSTHROUGH"))))
        .assertNext(msg -> assertThat(msg.contentType()).isEqualTo("text/csv"))
        .verifyComplete();
  }

  // --- json format ---

  @Test
  void process_jsonFormat_parsesStdoutIntoOutputField() {
    final Map<String, Object> config = Map.of("command", List.of("report"), "outputFormat", "JSON");
    gatewayReturns(successResult("{\"passed\": 10, \"failed\": 0}"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> {
          final Map<String, Object> payload = (Map<String, Object>) msg.payload();
          final Map<String, Object> output = (Map<String, Object>) payload.get("output");
          assertThat(output).containsEntry("passed", 10).containsEntry("failed", 0);
          assertThat(payload).containsEntry("exitCode", 0);
        })
        .verifyComplete();
  }

  @Test
  void process_jsonFormatInvalidOutputWithErrorMode_failsWithParseError() {
    final Map<String, Object> config = Map.of("command", List.of("report"), "outputFormat", "json");
    gatewayReturns(successResult("not json at all"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .verifyErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(WorkflowExecutionException.class);
          assertThat(error.getMessage()).contains("parse process output as JSON");
        });
  }

  @Test
  void process_jsonFormatInvalidOutputWithContinueMode_setsParseError() {
    final Map<String, Object> config =
        Map.of(
            "command", List.of("report"),
            "outputFormat", "JSON",
            "failureMode", "CONTINUE");
    gatewayReturns(successResult("not json at all"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> {
          final Map<String, Object> payload = (Map<String, Object>) msg.payload();
          assertThat(payload.get("output")).isNull();
          assertThat(payload.get("parseError")).asString().isNotEmpty();
        })
        .verifyComplete();
  }

  @Test
  void process_jsonFormatFailedProcessWithContinueMode_skipsParsing() {
    final Map<String, Object> config =
        Map.of(
            "command", List.of("report"),
            "outputFormat", "JSON",
            "failureMode", "CONTINUE");
    gatewayReturns(failedResult(1, "not json"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> {
          final Map<String, Object> payload = (Map<String, Object>) msg.payload();
          assertThat(payload).containsKey("output").doesNotContainKey("parseError");
          assertThat(payload.get("output")).isNull();
          assertThat(payload).containsEntry("exitCode", 1);
        })
        .verifyComplete();
  }

  // --- config resolution and spec building ---

  @Test
  void process_missingCommand_errorsWithIllegalArgument() {
    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(Map.of())))
        .verifyError(IllegalArgumentException.class);
  }

  @Test
  void process_emptyCommandList_errorsWithIllegalArgument() {
    StepVerifier.create(
            plugin.process(Flux.just(message("test")), NodeConfig.of(Map.of("command", List.of()))))
        .verifyError(IllegalArgumentException.class);
  }

  @Test
  void process_zeroTimeout_errorsWithIllegalArgument() {
    final Map<String, Object> config = Map.of("command", List.of("sleep", "1"), "timeout", 0);

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .verifyError(IllegalArgumentException.class);
  }

  @Test
  void process_defaultExecutionOptions_buildsSpecWithDefaults() {
    final Map<String, Object> config = Map.of("command", List.of("echo", "hello"));
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("hello")));

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    final ProcessExecutionSpec spec = specCaptor.getValue();
    assertThat(spec.command()).containsExactly("echo", "hello");
    assertThat(spec.workingDir()).isNull();
    assertThat(spec.timeoutSeconds()).isEqualTo(300L);
    assertThat(spec.env()).isEmpty();
    assertThat(spec.useShell()).isFalse();
    assertThat(spec.captureStderr()).isFalse();
    assertThat(spec.maxOutputLines()).isEqualTo(10_000);
    assertThat(spec.maxOutputBytes()).isEqualTo(10L * 1024 * 1024);
  }

  @Test
  void process_allExecutionOptionsProvided_buildsCompleteSpec() {
    final Map<String, Object> config = new HashMap<>();
    config.put("command", List.of("sh", "-c", "echo hello"));
    config.put("workingDir", "/home");
    config.put("timeout", 120);
    config.put("env", Map.of("PATH", "/usr/bin"));
    config.put("useShell", true);
    config.put("captureStderr", true);
    config.put("maxOutputLines", 50);
    config.put("maxOutputBytes", 2048);
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("hello")));

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    final ProcessExecutionSpec spec = specCaptor.getValue();
    assertThat(spec.command()).containsExactly("sh", "-c", "echo hello");
    assertThat(spec.workingDir()).isEqualTo("/home");
    assertThat(spec.timeoutSeconds()).isEqualTo(120L);
    assertThat(spec.env()).containsEntry("PATH", "/usr/bin");
    assertThat(spec.useShell()).isTrue();
    assertThat(spec.captureStderr()).isTrue();
    assertThat(spec.maxOutputLines()).isEqualTo(50);
    assertThat(spec.maxOutputBytes()).isEqualTo(2048L);
  }

  @Test
  void process_emptyStringWorkingDir_specGetsNull() {
    final Map<String, Object> config = Map.of("command", List.of("echo"), "workingDir", "");
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("out")));

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().workingDir()).isNull();
  }

  @Test
  void process_nullWorkingDirValue_resolvesToDefault() {
    final Map<String, Object> config = new HashMap<>();
    config.put("command", List.of("echo"));
    config.put("workingDir", null);
    gatewayReturns(successResult("out"));

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void process_envWithNullValues_filtersNullEntries() {
    final Map<String, Object> envWithNull = new HashMap<>();
    envWithNull.put("VAR1", "value1");
    envWithNull.put("VAR2", null);
    final Map<String, Object> config = Map.of("command", List.of("echo"), "env", envWithNull);
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("out")));

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().env())
        .containsEntry("VAR1", "value1")
        .doesNotContainKey("VAR2");
  }

  @Test
  void process_explicitNullEnv_resolvesToEmptyMap() {
    final Map<String, Object> config = new HashMap<>();
    config.put("command", List.of("echo"));
    config.put("env", null);
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("out")));

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().env()).isEmpty();
  }

  @Test
  void process_invalidOutputFormat_errorsWithIllegalArgument() {
    final Map<String, Object> config = Map.of("command", List.of("echo"), "outputFormat", "XML");

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .verifyErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(IllegalArgumentException.class);
          assertThat(error.getMessage()).contains("Unknown outputFormat");
        });
  }

  @Test
  void process_invalidFailureMode_errorsWithIllegalArgument() {
    final Map<String, Object> config = Map.of("command", List.of("echo"), "failureMode", "RETRY");

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .verifyErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(IllegalArgumentException.class);
          assertThat(error.getMessage()).contains("Unknown failureMode");
        });
  }

  // --- error propagation ---

  @Test
  void process_gatewayGenericError_propagates() {
    final Map<String, Object> config = Map.of("command", List.of("bad-command"));
    when(gateway.executeForResult(any(), any()))
        .thenReturn(Mono.error(new RuntimeException("Generic execution error")));

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .verifyError(RuntimeException.class);
  }

  @Test
  void process_gatewayWorkflowExecutionException_propagatesWithDetails() {
    final Map<String, Object> config = Map.of("command", List.of("fail"));
    when(gateway.executeForResult(any(), any()))
        .thenReturn(Mono.error(new WorkflowExecutionException("Workflow failed: exit code 5")));

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .verifyErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(WorkflowExecutionException.class);
          assertThat(error.getMessage()).contains("exit code");
        });
  }

  // --- stream behavior ---

  @Test
  void process_multipleMessagesInStream_processesSequentially() {
    final Map<String, Object> config =
        Map.of("command", List.of("echo", "hello"), "outputFormat", "PASSTHROUGH");
    gatewayReturns(successResult("hello"));

    StepVerifier.create(
            plugin.process(Flux.just(message("msg1"), message("msg2")), NodeConfig.of(config)))
        .assertNext(msg -> assertThat(msg.payload()).isEqualTo("msg1"))
        .assertNext(msg -> assertThat(msg.payload()).isEqualTo("msg2"))
        .verifyComplete();
  }

  // --- validateConfig ---

  @Test
  void validateConfig_missingCommand_errors() {
    StepVerifier.create(plugin.validateConfig(NodeConfig.of(Map.of())))
        .verifyError(IllegalArgumentException.class);
  }

  @Test
  void validateConfig_commandPresent_completes() {
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(Map.of("command", List.of("echo", "test")))))
        .verifyComplete();
  }

  @Test
  void validateConfig_nonPositiveNumericTimeout_errors() {
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(Map.of("command", List.of("echo"), "timeout", 0))))
        .verifyErrorSatisfies(
            error -> assertThat(error.getMessage()).contains("timeout must be positive"));
  }

  @Test
  void validateConfig_positiveNumericTimeout_completes() {
    StepVerifier.create(
            plugin.validateConfig(NodeConfig.of(Map.of("command", List.of("echo"), "timeout", 60))))
        .verifyComplete();
  }

  @Test
  void validateConfig_expressionTimeout_skipsNumericValidation() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(Map.of("command", List.of("echo"), "timeout", "${env.TIMEOUT}"))))
        .verifyComplete();
  }

  @Test
  void validateConfig_invalidOutputFormat_errors() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(Map.of("command", List.of("echo"), "outputFormat", "YAML"))))
        .verifyErrorSatisfies(
            error -> assertThat(error.getMessage()).contains("Unknown outputFormat"));
  }

  @Test
  void validateConfig_invalidFailureMode_errors() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(Map.of("command", List.of("echo"), "failureMode", "IGNORE"))))
        .verifyErrorSatisfies(
            error -> assertThat(error.getMessage()).contains("Unknown failureMode"));
  }

  @Test
  void validateConfig_validFormatsAndModes_completes() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(
                    Map.of(
                        "command", List.of("echo"),
                        "outputFormat", "json",
                        "failureMode", "continue",
                        "inputMode", "stdin"))))
        .verifyComplete();
  }

  @Test
  void validateConfig_invalidInputMode_errors() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(Map.of("command", List.of("echo"), "inputMode", "SOCKET"))))
        .verifyErrorSatisfies(
            error -> assertThat(error.getMessage()).contains("Unknown inputMode"));
  }

  // --- message-aware variable resolution ---

  @Test
  void process_templatedCommand_resolvedAgainstInputMessage() {
    final Message<?> input = message(Map.of("version", "1.2.3"));
    when(resolver.resolve(eq("${payload.version}"), any())).thenReturn(Mono.just("1.2.3"));
    final Map<String, Object> config = Map.of("command", List.of("deploy", "${payload.version}"));
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().command()).containsExactly("deploy", "1.2.3");
    final ArgumentCaptor<Message<?>> messageCaptor = ArgumentCaptor.forClass(Message.class);
    verify(resolver, atLeastOnce()).resolve(any(), messageCaptor.capture());
    assertThat(messageCaptor.getAllValues()).contains(input);
  }

  // --- inputMode: ENV ---

  @Test
  void process_inputModeEnv_exportsMetadataAndPayload() {
    final Message<?> input =
        message("data-payload").withMetadata(Map.of("buildId", "42", "user.name", "jo"));
    final Map<String, Object> config = Map.of("command", List.of("echo"), "inputMode", "ENV");
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().env())
        .containsEntry("YUKTA_METADATA_BUILDID", "42")
        .containsEntry("YUKTA_METADATA_USER_NAME", "jo")
        .containsEntry("YUKTA_PAYLOAD", "data-payload");
  }

  @Test
  void process_inputModeEnvWithMapPayload_exportsPayloadAsJson() {
    final Message<?> input = message(Map.of("key", "value"));
    final Map<String, Object> config = Map.of("command", List.of("echo"), "inputMode", "env");
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().env()).containsEntry("YUKTA_PAYLOAD", "{\"key\":\"value\"}");
  }

  @Test
  void process_inputModeEnv_explicitEnvWinsOverExportedValues() {
    final Message<?> input = message("payload-value");
    final Map<String, Object> config =
        Map.of(
            "command", List.of("echo"),
            "inputMode", "ENV",
            "env", Map.of("YUKTA_PAYLOAD", "explicit-override"));
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().env()).containsEntry("YUKTA_PAYLOAD", "explicit-override");
  }

  @Test
  void process_inputModeEnvWithNullPayloadAndNullMetadataValue_skipsThem() {
    // DefaultMessage forbids null metadata values, so use a mock to cover the defensive branches
    final Map<String, Object> metadata = new HashMap<>();
    metadata.put("present", "yes");
    metadata.put("absent", null);
    final Message<?> input = mock(DefaultMessage.class);
    // First call (env export) sees the null value; later calls (output message construction)
    // get a null-free view since DefaultMessage rejects null metadata values
    when(input.metadata()).thenReturn(metadata, Map.of("present", "yes"));
    when(input.payload()).thenReturn(null);
    final Map<String, Object> config = Map.of("command", List.of("echo"), "inputMode", "ENV");
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().env())
        .containsEntry("YUKTA_METADATA_PRESENT", "yes")
        .doesNotContainKey("YUKTA_METADATA_ABSENT")
        .doesNotContainKey("YUKTA_PAYLOAD");
  }

  // --- inputMode: STDIN ---

  @Test
  void process_inputModeStdinWithStringPayload_writesPayloadAsIs() {
    final Message<?> input = message("line1\nline2");
    final Map<String, Object> config = Map.of("command", List.of("cat"), "inputMode", "STDIN");
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().stdin()).isEqualTo("line1\nline2");
  }

  @Test
  void process_inputModeStdinWithMapPayload_writesPayloadAsJson() {
    final Message<?> input = message(Map.of("key", "value"));
    final Map<String, Object> config = Map.of("command", List.of("cat"), "inputMode", "stdin");
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().stdin()).isEqualTo("{\"key\":\"value\"}");
  }

  @Test
  void process_inputModeStdinWithNullPayload_writesNothing() {
    final Message<?> input = message(null);
    final Map<String, Object> config = Map.of("command", List.of("cat"), "inputMode", "STDIN");
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().stdin()).isNull();
  }

  @Test
  void process_inputModeNoneExplicit_doesNotTouchEnvOrStdin() {
    final Message<?> input = message("payload").withMetadata(Map.of("buildId", "42"));
    final Map<String, Object> config = Map.of("command", List.of("echo"), "inputMode", "NONE");
    final ArgumentCaptor<ProcessExecutionSpec> specCaptor =
        ArgumentCaptor.forClass(ProcessExecutionSpec.class);
    when(gateway.executeForResult(specCaptor.capture(), any()))
        .thenReturn(Mono.just(successResult("ok")));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(specCaptor.getValue().env()).isEmpty();
    assertThat(specCaptor.getValue().stdin()).isNull();
  }

  @Test
  void process_inputModeStdinWithUnserializablePayload_failsWithWorkflowException() {
    final Message<?> input = message(new Unserializable());
    final Map<String, Object> config = Map.of("command", List.of("cat"), "inputMode", "STDIN");
    gatewayReturns(successResult("ok"));

    StepVerifier.create(plugin.process(Flux.just(input), NodeConfig.of(config)))
        .verifyErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(WorkflowExecutionException.class);
          assertThat(error.getMessage()).contains("serialize input payload");
        });
  }

  @Test
  void process_invalidInputMode_errorsWithIllegalArgument() {
    final Map<String, Object> config = Map.of("command", List.of("echo"), "inputMode", "PIPE");

    StepVerifier.create(plugin.process(Flux.just(message("test")), NodeConfig.of(config)))
        .verifyErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(IllegalArgumentException.class);
          assertThat(error.getMessage()).contains("Unknown inputMode");
        });
  }

  // --- routeByExitCode: success/failure output ports ---

  @Test
  void getOutputPorts_defaultConfig_singleDefaultPort() {
    assertThat(plugin.getOutputPorts(NodeConfig.of(Map.of("command", List.of("echo")))))
        .containsExactly("default");
  }

  @Test
  void getOutputPorts_routeByExitCode_successAndFailurePorts() {
    assertThat(plugin.getOutputPorts(NodeConfig.of(Map.of("routeByExitCode", true))))
        .containsExactly("success", "failure");
  }

  @Test
  void process_routeByExitCodeSuccess_stampsSuccessPort() {
    final Map<String, Object> config =
        Map.of("command", List.of("echo"), "failureMode", "CONTINUE", "routeByExitCode", true);
    gatewayReturns(successResult("ok"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> assertThat(msg.sourcePort()).isEqualTo("success"))
        .verifyComplete();
  }

  @Test
  void process_routeByExitCodeNonZeroExit_stampsFailurePort() {
    final Map<String, Object> config =
        Map.of("command", List.of("false"), "failureMode", "CONTINUE", "routeByExitCode", true);
    gatewayReturns(failedResult(3, "boom"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> {
          assertThat(msg.sourcePort()).isEqualTo("failure");
          assertThat(msg.metadata().get("exitCode")).isEqualTo(3);
        })
        .verifyComplete();
  }

  @Test
  void process_routeByExitCodeCommandNotInstalled_stampsFailurePort() {
    final Map<String, Object> config =
        Map.of("command", List.of("uv"), "failureMode", "CONTINUE", "routeByExitCode", true);
    when(gateway.executeForResult(any(), any()))
        .thenReturn(Mono.error(new IOException("Cannot run program \"uv\"")));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> {
          assertThat(msg.sourcePort()).isEqualTo("failure");
          assertThat(msg.metadata().get("exitCode")).isEqualTo(127);
        })
        .verifyComplete();
  }

  @Test
  void process_commandNotInstalled_errorsWhenFailureModeIsError() {
    when(gateway.executeForResult(any(), any())).thenReturn(Mono.error(new IOException("no such")));

    StepVerifier.create(
            plugin.process(
                Flux.just(message("input")), NodeConfig.of(Map.of("command", List.of("uv")))))
        .expectError(IOException.class)
        .verify();
  }

  @Test
  void process_routeByExitCodeTimeout_stampsFailurePort() {
    final Map<String, Object> config =
        Map.of(
            "command", List.of("sleep", "99"), "failureMode", "CONTINUE", "routeByExitCode", true);
    gatewayReturns(timedOutResult());

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> assertThat(msg.sourcePort()).isEqualTo("failure"))
        .verifyComplete();
  }

  @Test
  void process_routeByExitCodeWithoutContinueMode_errorsWithIllegalArgument() {
    final Map<String, Object> config = Map.of("command", List.of("echo"), "routeByExitCode", true);
    gatewayReturns(successResult("ok"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .verifyErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(IllegalArgumentException.class);
          assertThat(error.getMessage()).contains("requires failureMode: CONTINUE");
        });
  }

  @Test
  void process_withoutRouting_leavesSourcePortUntouched() {
    final Map<String, Object> config = Map.of("command", List.of("echo"));
    gatewayReturns(successResult("ok"));

    StepVerifier.create(plugin.process(Flux.just(message("input")), NodeConfig.of(config)))
        .assertNext(msg -> assertThat(msg.sourcePort()).isNull())
        .verifyComplete();
  }

  @Test
  void validateConfig_routeByExitCodeWithoutContinue_errors() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(Map.of("command", List.of("echo"), "routeByExitCode", true))))
        .verifyErrorSatisfies(
            error -> assertThat(error.getMessage()).contains("requires failureMode: CONTINUE"));
  }

  @Test
  void validateConfig_routeByExitCodeWithContinue_completes() {
    StepVerifier.create(
            plugin.validateConfig(
                NodeConfig.of(
                    Map.of(
                        "command",
                        List.of("echo"),
                        "failureMode",
                        "CONTINUE",
                        "routeByExitCode",
                        true))))
        .verifyComplete();
  }

  /** Payload whose serialization deterministically fails. */
  @SuppressWarnings({"PMD.CommentDefaultAccessModifier", "PMD.PublicMemberInNonPublicType"})
  static final class Unserializable {
    public String getValue() {
      throw new IllegalStateException("boom");
    }
  }

  @Test
  void defaultTimeout_followsTheProcessTimeoutPlusMargin() {
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of())))
        .isEqualTo(Duration.ofSeconds(330));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of("timeout", 600L))))
        .isEqualTo(Duration.ofSeconds(660));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of("timeout", 2))))
        .isEqualTo(Duration.ofSeconds(7));
  }

  @Test
  void defaultTimeout_ignoresUnusableTimeout() {
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of("timeout", -1))))
        .isEqualTo(Duration.ofSeconds(330));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of("timeout", 0))))
        .isEqualTo(Duration.ofSeconds(330));
    assertThat(plugin.getDefaultTimeout(NodeConfig.of(Map.of("timeout", "#{expr}"))))
        .isEqualTo(Duration.ofSeconds(330));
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
    plugin = new ProcessExecutorPlugin(gateway, resolver, provider(counts), new ObjectMapper());
    gatewayReturns(successResult("hello"));
    StepVerifier.create(
            plugin.process(
                Flux.just(message("input")),
                NodeConfig.of(Map.of("command", List.of("echo", "hello")))))
        .expectNextCount(1)
        .verifyComplete();
    assertThat(counts).containsExactly("process:OK");
    assertThat(
            new ProcessExecutorPlugin(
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
