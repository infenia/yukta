// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.e2e.support.Api;
import com.infenia.yukta.e2e.support.E2eTest;
import com.infenia.yukta.e2e.support.YuktaServer;
import com.infenia.yukta.security.ApiRole;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

/**
 * Throws malformed, oversized, deeply nested and mistyped bodies at the REST and MCP entry points
 * of the real application. Whatever the body: a defined 2xx or 4xx answer (never 5xx), no stack
 * trace in it, an answer within a time limit, and a server that still works afterwards (requirement
 * R7 of ASSURANCE.md: input is bounded in size, time and shape).
 *
 * <p>Cases come from a seeded {@link Random}. A failure prints its target, seed and mutation;
 * replay with {@code -Dyukta.fuzz.seed=<seed> -Dyukta.fuzz.tries=1}. The nightly run raises the
 * count with {@code -PfuzzTries=...} and picks a random seed with {@code -PfuzzSeed=random}.
 */
@E2eTest
@SuppressWarnings({
  "PMD.SignatureDeclareThrowsException",
  "PMD.TooManyMethods",
  "PMD.AvoidDuplicateLiterals",
  "PMD.CyclomaticComplexity",
  "PMD.UnitTestShouldIncludeAssert"
})
@NoArgsConstructor
@ExpectedErrorLog(
    sometimes = {
      "ERROR org.springframework.ai.mcp.server.webflux.transport.WebFluxStatelessServerTransport -"
          + " ",
      "ERROR com.infenia.yukta.service.orchestrator.validator.WorkflowValidator - ",
      "ERROR com.infenia.yukta.plugin.core.transformer.MapperProcessor - ",
      "ERROR com.infenia.yukta.service.control.ControlBusService - ",
      "ERROR com.infenia.yukta.service.session.SessionService - ",
      "ERROR com.infenia.yukta.service.control.gateway.WorkflowService - ",
      "ERROR com.infenia.yukta.exception.GlobalExceptionHandler - ",
      "ERROR com.infenia.yukta.service.orchestrator.WorkflowOrchestrator - ",
      "ERROR com.infenia.yukta.service.orchestrator.preparator.WorkflowPreparator - ",
      "ERROR com.infenia.yukta.service.orchestrator.strategy.StreamAssemblyHelper - ",
      "ERROR com.infenia.yukta.service.orchestrator.stream.NodeStreams - ",
      "ERROR com.infenia.yukta.service.orchestrator.stream.StreamTopologyDecorator - "
    })
class BoundaryFuzzE2eTest {

  private static final Duration LIMIT = Duration.ofSeconds(15);
  private static final String WORKFLOW =
      """
      {"workflowId":"w","description":"d","nodes":[
         {"nodeId":"t","type":"API_TRIGGER","config":{}},
         {"nodeId":"m","type":"MAPPER","config":{"mode":"PROJECTION","mapping":{"g":"payload.n"}}},
         {"nodeId":"e","type":"CONSOLE_TERMINAL","config":{}}],
        "edges":[{"source":"t","target":"m"},{"source":"m","target":"e"}]}
      """;
  private static final String SESSION =
      "{\"sessionId\":\"fuzz\",\"name\":\"Fuzz\",\"description\":\"d\",\"initiator\":\"me\","
          + "\"projectPath\":\"/tmp\",\"workflows\":["
          + WORKFLOW.strip()
          + "]}";
  private static final String START = "{\"payload\":{\"n\":1}}";
  private static final String MCP_CREATE =
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
          + "\"params\":{\"name\":\"create_session\","
          + "\"arguments\":{\"config\":"
          + SESSION.strip()
          + "}}}";
  private static final String MCP_START =
      "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\","
          + "\"params\":{\"name\":\"start_workflow\","
          + "\"arguments\":{\"sessionId\":\"fuzz\",\"workflowId\":\"w\",\"payload\":{\"n\":1}}}}";
  private static final int[] DEPTHS = {5, 1500, 30_000};
  private static final String[] ODD_BODIES = {
    "", " ", "null", "[]", "0", "true", "\"s\"", "<xml/>", "\u0000\u0001\u0002"
  };
  private static final String NOISE = "{}[]\":,\\\u0000\n\té😀-0.1e9truefalsenull";
  private static final List<String> MARKERS =
      List.of("\tat com.infenia", "\tat java.", "\tat org.springframework", "\"stackTrace\"");

  private static final String KEY = YuktaServer.key(ApiRole.ADMIN);

  private final HttpClient client = HttpClient.newHttpClient();

  /** The sessions the cases may have created. */
  @AfterAll
  static void deleteFuzzSessions() {
    final Api api = Api.forRole(ApiRole.ADMIN);
    api.call("DELETE", "/api/v1/sessions/fuzz", null);
    api.call("DELETE", "/api/v1/sessions/big", null);
  }

  private static int tries() {
    return Integer.getInteger("yukta.fuzz.tries", 40);
  }

  private static long baseSeed() {
    final String seed = System.getProperty("yukta.fuzz.seed", "20261024");
    return "random".equals(seed) ? System.nanoTime() : Long.parseLong(seed);
  }

  /** One mutation of {@code base}; the first element names it for the failure message. */
  private static List<String> mutate(final Random random, final String base) {
    final String text = base.strip();
    final int at = random.nextInt(Math.max(1, text.length()));
    final int op = random.nextInt(11);
    final String name = "op" + op;
    final String body;
    switch (op) {
      case 0 -> body = text.substring(0, at);
      case 1 ->
          body =
              text.substring(0, at)
                  + NOISE.charAt(random.nextInt(NOISE.length()))
                  + text.substring(at + 1);
      case 2 ->
          body =
              text.substring(0, at)
                  + text.substring(Math.min(text.length(), at + 1 + random.nextInt(40)));
      case 3 ->
          body =
              text.substring(0, at)
                  + text.substring(at, Math.min(text.length(), at + 30))
                      .repeat(1 + random.nextInt(50))
                  + text.substring(at);
      case 4 -> {
        final int depth = DEPTHS[random.nextInt(DEPTHS.length)];
        body = "[".repeat(depth) + text + "]".repeat(depth);
      }
      case 5 ->
          body = text.replace("{", random.nextBoolean() ? "[" : "\"").replace("\"w\"", "null");
      case 6 ->
          body = text.replace("\"fuzz\"", "\"" + "a".repeat(1 + random.nextInt(200_000)) + "\"");
      case 7 ->
          body =
              text.substring(0, text.length() - 1)
                  + ",\"pad\":\""
                  + "x".repeat(random.nextInt(3_000_000))
                  + "\"}";
      case 8 -> body = ODD_BODIES[random.nextInt(ODD_BODIES.length)];
      case 9 -> body = text.replace("\"fuzz\"", "\"\\ud800\\u0000\\ud83d\"");
      default ->
          body =
              text.replace("\"e\"", "\"t\"")
                  .replace("\"m\"", "\"" + "m".repeat(random.nextInt(5000)) + "\"");
    }
    return List.of(name, body);
  }

  private void check(final String target, final String path, final String base, final long seed)
      throws Exception {
    final Random random = new Random(seed);
    final List<String> mutation = mutate(random, base);
    final String body = mutation.get(1);
    final String what =
        target
            + " seed="
            + seed
            + " "
            + mutation.get(0)
            + " bodyLength="
            + body.length()
            + " bodyStart="
            + body.substring(0, Math.min(700, body.length())).replace("\n", " ");
    final long started = System.nanoTime();
    final HttpResponse<String> response =
        client.send(
            HttpRequest.newBuilder(URI.create(YuktaServer.baseUrl() + path))
                .timeout(LIMIT)
                .header("X-API-Key", KEY)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode())
        .as(
            "status for %s, answered %s",
            what, response.body().substring(0, Math.min(300, response.body().length())))
        .isLessThan(500);
    assertThat(Duration.ofNanos(System.nanoTime() - started))
        .as("time for %s", what)
        .isLessThan(LIMIT);
    for (final String marker : MARKERS) {
      assertThat(response.body())
          .as("a stack trace in the answer to %s", what)
          .doesNotContain(marker);
    }
  }

  private void run(final String target, final String path, final String base) throws Exception {
    final long seed = baseSeed();
    for (int i = 0; i < tries(); i++) {
      check(target, path, base, seed + i);
    }
  }

  @Test
  void createSession_neverAnswers5xx() throws Exception {
    run("POST /api/v1/sessions", "/api/v1/sessions", SESSION);
  }

  @Test
  void validateSession_neverAnswers5xx() throws Exception {
    run("POST /api/v1/sessions/validate", "/api/v1/sessions/validate", WORKFLOW);
  }

  @Test
  void startWorkflow_neverAnswers5xx() throws Exception {
    final String path = "/api/v1/sessions/fuzz/workflows/w/executions";
    run("POST " + path, path, START);
  }

  @Test
  void mcpCreateSession_neverAnswers5xx() throws Exception {
    run("POST /mcp create_session", "/mcp", MCP_CREATE);
  }

  @Test
  void mcpStartWorkflow_neverAnswers5xx() throws Exception {
    run("POST /mcp start_workflow", "/mcp", MCP_START);
  }

  @Test
  void largeButValidWorkflow_isAnsweredWithoutA5xx() throws Exception {
    final List<String> nodes = new ArrayList<>();
    final List<String> edges = new ArrayList<>();
    nodes.add("{\"nodeId\":\"t\",\"type\":\"API_TRIGGER\",\"config\":{}}");
    String previous = "t";
    for (int i = 0; i < 5000; i++) {
      nodes.add(
          "{\"nodeId\":\"n"
              + i
              + "\",\"type\":\"MAPPER\",\"config\":{\"mode\":\"PROJECTION\",\"mapping\":{}}}");
      edges.add("{\"source\":\"" + previous + "\",\"target\":\"n" + i + "\"}");
      previous = "n" + i;
    }
    nodes.add("{\"nodeId\":\"e\",\"type\":\"CONSOLE_TERMINAL\",\"config\":{}}");
    edges.add("{\"source\":\"" + previous + "\",\"target\":\"e\"}");
    final String big =
        "{\"sessionId\":\"big\",\"name\":\"Big\",\"description\":\"d\","
            + "\"initiator\":\"me\",\"projectPath\":\"/tmp\","
            + "\"workflows\":{\"w\":{\"workflowId\":\"w\",\"description\":\"d\",\"nodes\":["
            + String.join(",", nodes)
            + "],\"edges\":["
            + String.join(",", edges)
            + "]}}}";
    final long started = System.nanoTime();
    final HttpResponse<String> response =
        client.send(
            HttpRequest.newBuilder(URI.create(YuktaServer.baseUrl() + "/api/v1/sessions"))
                .timeout(LIMIT)
                .header("X-API-Key", KEY)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(big))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).as("status for a 5000-node workflow").isLessThan(500);
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(LIMIT);
  }

  private HttpResponse<String> send(final String path, final String body) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create(YuktaServer.baseUrl() + path))
            .timeout(LIMIT)
            .header("X-API-Key", KEY)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void mcpMalformedMessage_is400WithoutStackTrace() throws Exception {
    final String broken = MCP_START.substring(0, 40) + MCP_START.substring(60);
    final HttpResponse<String> response = send("/mcp", broken);

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.body()).contains("\"code\":-32600").doesNotContain("stackTrace");
  }

  @Test
  void mcpOversizedBody_is413() throws Exception {
    final String padded =
        MCP_START.substring(0, MCP_START.length() - 1)
            + ",\"pad\":\""
            + "x".repeat(2_200_000)
            + "\"}";

    assertThat(send("/mcp", padded).statusCode()).isEqualTo(413);
  }

  @Test
  void mcpNullBody_is400_andUnknownMethod_isJsonRpcMethodNotFound() throws Exception {
    assertThat(send("/mcp", "null").statusCode()).isEqualTo(400);

    // MCP SDK 2.1.0 answers an unknown method with HTTP 200 and a JSON-RPC -32601 error body
    final HttpResponse<String> unknown =
        send("/mcp", MCP_START.replace("tools/call", "tools/eall"));
    assertThat(unknown.statusCode()).isEqualTo(200);
    assertThat(unknown.body()).contains("\"code\":-32601");
  }

  @Test
  void serverStillWorks_afterTheFuzzing() throws Exception {
    run("POST /api/v1/sessions", "/api/v1/sessions", SESSION);
    final HttpResponse<String> health =
        client.send(
            HttpRequest.newBuilder(URI.create(YuktaServer.baseUrl() + "/actuator/health"))
                .header("X-API-Key", KEY)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(health.body()).contains("\"status\":\"UP\"");
    final HttpResponse<String> valid =
        client.send(
            HttpRequest.newBuilder(URI.create(YuktaServer.baseUrl() + "/api/v1/sessions/validate"))
                .header("X-API-Key", KEY)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(WORKFLOW))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(valid.statusCode()).as(valid.body()).isLessThan(300);
  }
}
