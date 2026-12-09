// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.e2e.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.infenia.yukta.e2e.support.Api;
import com.infenia.yukta.e2e.support.E2eTest;
import com.infenia.yukta.e2e.support.Scenarios;
import com.infenia.yukta.security.ApiRole;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Stream;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The bundled examples as tests. Each {@code examples/NN-*} directory with a {@code run.sh} is
 * either run here (the session is applied and the workflows {@code run.sh} runs are started with
 * its sample payloads, and the same outcome is checked) or skipped with the reason below. A new
 * example that is neither fails this test, so it cannot be added unnoticed. The scripts stay for
 * users and for the nightly {@code examples-nightly.yml}.
 */
@E2eTest
@NoArgsConstructor
@SuppressWarnings({
  "PMD.AvoidDuplicateLiterals",
  "PMD.TooManyMethods",
  "PMD.UnitTestShouldIncludeAssert"
})
class ExamplesE2eTest {

  private static final Path EXAMPLES = Path.of("..", "examples");
  private static final Duration WAIT = Duration.ofSeconds(60);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Examples with a {@code run.sh} that this test does not run, and why. */
  private static final Map<String, String> SKIPPED =
      Map.ofEntries(
          Map.entry(
              "11-agent-verification",
              "its checks run the scripts patch-guard.sh and patch-guard-test.sh"),
          Map.entry(
              "02-release-approval",
              "drives release.sh and a supervisor through several signals in run.sh"),
          Map.entry(
              "18-todo-run", "needs git, uv, bun or node, the network, and ports 8000 and 5173"),
          Map.entry(
              "19-todo-ci", "needs git, uv, bun or node and the network; run.sh runs the pipeline"),
          Map.entry(
              "12-alert-triage",
              "starts a local pager with python3 and needs jq-driven escalations"),
          Map.entry(
              "13-mcp-agent",
              "drives /mcp with curl JSON-RPC; run-all.sh covers it in the nightly"),
          Map.entry(
              "05-model-promotion", "a multi-round review across sub-workflows, driven by run.sh"),
          Map.entry(
              "06-security-findings",
              "a batch with a human decision per finding, driven by run.sh"),
          Map.entry("14-supervisor-agents", "needs the Python and Go agents of the example"),
          Map.entry(
              "16-agent-console", "needs the fake-agent harness (AGENT_SESSION with a PTY host)"),
          Map.entry(
              "17-ask-random-question",
              "needs shuf and echo; run.sh answers its two input requests"));

  private final Api admin = Api.forRole(ApiRole.ADMIN);

  /** The example folders: {@code examples/<category>/<NN-name>}, the ones with a run.sh. */
  /* default */ static Stream<String> exampleDirs() throws IOException {
    try (Stream<Path> dirs = Files.walk(EXAMPLES, 2)) {
      return dirs
          .filter(d -> Files.exists(d.resolve("run.sh")))
          .map(d -> String.valueOf(d.getFileName()))
          .sorted()
          .toList()
          .stream();
    }
  }

  /** The folder of one example, wherever its category holds it. */
  private static Path dir(final String example) throws IOException {
    try (Stream<Path> dirs = Files.walk(EXAMPLES, 2)) {
      return dirs.filter(
              d -> Files.isDirectory(d) && example.equals(String.valueOf(d.getFileName())))
          .findFirst()
          .orElseThrow(() -> new AssertionError("no example folder " + example));
    }
  }

  private static String session(final String example) throws IOException {
    return Files.readString(dir(example).resolve("session.json"));
  }

  private static Map<String, Object> payload(final String example, final String file)
      throws IOException {
    return JSON.readValue(
        Files.readString(dir(example).resolve(file)),
        new tools.jackson.core.type.TypeReference<>() {});
  }

  private String run(
      final Scenarios scenarios,
      final String session,
      final String workflow,
      final Map<String, Object> payload,
      final String expectedStatus) {
    final String execution = scenarios.startWorkflow(session, workflow, payload);
    final String logs = logsWhenDone(scenarios, session, execution);
    assertThat(scenarios.awaitTerminal(execution, WAIT).path("status").asString())
        .as(logs)
        .isEqualTo(expectedStatus);
    return logs;
  }

  private String logsWhenDone(
      final Scenarios scenarios, final String session, final String execution) {
    scenarios.awaitTerminal(execution, WAIT);
    return Api.eventsUntilEnd(
        admin.client().get().uri("/api/v1/executions/{e}/logs?sessionId={s}", execution, session),
        WAIT);
  }

  /** Starts a run that waits for a person, answers its approval, and returns the logs. */
  private String runWithAnswer(
      final Scenarios scenarios,
      final String session,
      final String workflow,
      final Map<String, Object> payload,
      final String node,
      final String decision) {
    final String execution = scenarios.startWorkflow(session, workflow, payload);
    final JsonNode[] request = new JsonNode[1];
    await()
        .atMost(WAIT)
        .until(() -> {
          for (final JsonNode r :
              admin
                  .data(admin.client().get().uri("/api/v1/sessions/{s}/inputs", session).exchange())
                  .path("items")) {
            if (execution.equals(r.path("executionId").asString())
                && node.equals(r.path("nodeId").asString())) {
              request[0] = r;
            }
          }
          return request[0] != null;
        });
    final Api.Reply answered =
        admin.call(
            "POST",
            "/api/v1/executions/"
                + execution
                + "/inputs/"
                + request[0].path("id").asString()
                + "/answer",
            "{\"decision\":\""
                + decision
                + "\",\"expectedVersion\":"
                + request[0].path("version")
                + "}");
    assertThat(answered.status()).as(answered.body()).isEqualTo(200);
    return logsWhenDone(scenarios, session, execution);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("exampleDirs")
  void everyExampleWithRunScriptIsRunOrSkippedWithReason(
      final String example, final Scenarios scenarios) throws IOException {
    if (SKIPPED.containsKey(example)) {
      Assumptions.abort(SKIPPED.get(example));
    }
    switch (example) {
      case "01-hello-world" -> helloWorld(scenarios);
      case "03-pr-risk-gate" -> prRiskGate(scenarios);
      case "04-dependency-updates" -> dependencyUpdates(scenarios);
      case "10-inbox-notification" -> inboxNotification(scenarios);
      default ->
          throw new AssertionError(
              example + " has a run.sh but is neither run nor listed in SKIPPED with a reason");
    }
  }

  private void helloWorld(final Scenarios scenarios) throws IOException {
    final String example = "01-hello-world";
    final String session = scenarios.applySession(session(example));

    assertThat(run(scenarios, session, "hello", Map.of(), "SUCCEEDED"))
        .contains("Hello, Yukta! Digit 5 is odd.");
    assertThat(run(scenarios, session, "hello", payload(example, "odd.json"), "SUCCEEDED"))
        .contains("Hello, Grace! Digit 5 is odd.");
    assertThat(run(scenarios, session, "hello", payload(example, "even.json"), "SUCCEEDED"))
        .contains("Hello, Lovelace! Digit 8 is even.");
    assertThat(run(scenarios, session, "hello", Map.of("text", ""), "SUCCEEDED"))
        .contains("Hello, Yukta!");
  }

  private void inboxNotification(final Scenarios scenarios) throws IOException {
    final String session = scenarios.applySession(session("10-inbox-notification"));

    assertThat(run(scenarios, session, "report", Map.of(), "SUCCEEDED"))
        .contains("nightly report ready");
    await()
        .atMost(WAIT)
        .untilAsserted(() ->
            assertThat(admin.call("GET", "/api/v1/notifications?kind=INFO", null).body())
                .contains("Nightly report ready"));
  }

  private void prRiskGate(final Scenarios scenarios) throws IOException {
    Files.createDirectories(Path.of("/tmp/yukta-examples/pr-risk-gate"));
    final String example = "03-pr-risk-gate";
    final String session = scenarios.applySession(session(example));

    assertThat(run(scenarios, session, "pr", payload(example, "low-risk.json"), "SUCCEEDED"))
        .contains("decision=MERGED", "decidedBy=rules", "PR PR-1001: MERGED by rules");
    assertThat(run(scenarios, session, "pr", payload(example, "high-risk.json"), "SUCCEEDED"))
        .contains("decision=BLOCKED", "decidedBy=rules", "PR PR-1002: BLOCKED by rules");
    final String invalid =
        run(scenarios, session, "pr", payload(example, "invalid.json"), "SUCCEEDED");
    assertThat(invalid).contains("decision=NEEDS_INFO", "PR PR-1004: NEEDS_INFO by validator");
    assertThat(invalid).doesNotContain("score=");
    assertThat(
            runWithAnswer(
                scenarios,
                session,
                "pr",
                payload(example, "borderline.json"),
                "reviewer",
                "approve"))
        .contains("PR PR-1003: MERGED by reviewer");
    assertThat(
            runWithAnswer(
                scenarios,
                session,
                "pr",
                payload(example, "borderline.json"),
                "reviewer",
                "decline"))
        .contains("PR PR-1003: BLOCKED by reviewer");
  }

  private void dependencyUpdates(final Scenarios scenarios) throws IOException {
    Files.createDirectories(Path.of("/tmp/yukta-examples/dependency-updates"));
    final String example = "04-dependency-updates";
    final String session = scenarios.applySession(session(example));

    assertThat(run(scenarios, session, "updates", payload(example, "invalid.json"), "SUCCEEDED"))
        .contains("decision=NEEDS_INFO");
    assertThat(
            runWithAnswer(
                scenarios,
                session,
                "updates",
                payload(example, "major-bump.json"),
                "review-queue",
                "approve"))
        .contains("decidedBy=maintainer", "decision=MERGE_APPROVED");
    assertThat(
            runWithAnswer(
                scenarios,
                session,
                "updates",
                payload(example, "major-bump.json"),
                "review-queue",
                "deny"))
        .contains("decision=MERGE_DENIED");
  }
}
