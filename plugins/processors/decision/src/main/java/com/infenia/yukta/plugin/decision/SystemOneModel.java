// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.decision;

import com.infenia.yukta.plugin.ai.Answer;
import com.infenia.yukta.plugin.ai.ModelSpec;
import com.infenia.yukta.plugin.ai.Question;
import com.infenia.yukta.plugin.core.ConfigField;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks Ollama's System One endpoint (<a href="https://docs.ollama.com/api/systemone">{@code POST
 * /v1/systemone}</a>). The probabilities are the model's own and calibrated, and one call answers
 * all questions.
 */
@Component
@SuppressWarnings("PMD.UseConcurrentHashMap")
public final class SystemOneModel implements DecisionBackend {

  /** The endpoint, below the base URL. */
  private static final String PATH = "/v1/systemone";

  /** Longest part of an error response body kept in the exception. */
  private static final int ERROR_BODY_MAX = 500;

  /** Shared JSON mapper. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** HTTP client. */
  private final WebClient client;

  /**
   * Creates the model.
   *
   * @param builder the web client builder
   */
  public SystemOneModel(final WebClient.Builder builder) {
    this.client = builder.build();
  }

  @Override
  public String kind() {
    return "systemone";
  }

  @Override
  public String description() {
    return "Ollama System One (0.35+): a small local model with constrained answers and calibrated"
        + " probabilities. The default; needs no API key. Use a chat backend where Ollama"
        + " is not available.";
  }

  @Override
  public List<ConfigField> options() {
    return List.of(
        ConfigField.required("model", ConfigField.Type.STRING, "Decision model, e.g. tev1:0.8b"),
        ConfigField.optional(
            "baseUrl", ConfigField.Type.STRING, "http://localhost:11434", "Ollama base URL"),
        ConfigField.optional(
            "keepAlive", ConfigField.Type.STRING, null, "How long Ollama keeps the model loaded"),
        ConfigField.optional(
            "numCtx", ConfigField.Type.NUMBER, null, "Context size to load the model with"),
        ConfigField.optional("timeout", ConfigField.Type.NUMBER, 30, "Timeout in seconds"));
  }

  @Override
  public Mono<Map<String, Answer>> answer(
      final ModelSpec spec, final String state, final Map<String, Question> questions) {
    return Mono.fromSupplier(() -> JSON.writeValueAsString(request(spec, state, questions)))
        .flatMap(body -> send(spec, body))
        .map(body -> parse(JSON.readTree(body), questions));
  }

  private Mono<String> send(final ModelSpec spec, final String request) {
    return client
        .post()
        .uri(spec.baseUrl() + PATH)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(request)
        .retrieve()
        .onStatus(
            HttpStatusCode::isError,
            response ->
                response
                    .bodyToMono(String.class)
                    .defaultIfEmpty("")
                    .map(body ->
                        new IllegalStateException(
                            "System One answered "
                                + response.statusCode()
                                + ": "
                                + body.substring(0, Math.min(body.length(), ERROR_BODY_MAX)))))
        .bodyToMono(String.class)
        .timeout(spec.timeout());
  }

  private static Map<String, Object> request(
      final ModelSpec spec, final String state, final Map<String, Question> questions) {
    final Map<String, Object> asked = new LinkedHashMap<>();
    questions.forEach((name, question) -> asked.put(name, ask(question)));
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", spec.model());
    body.put("state", state);
    body.put("questions", asked);
    if (spec.keepAlive() != null) {
      body.put("keep_alive", spec.keepAlive());
    }
    if (spec.numCtx() != null) {
      body.put("options", Map.of("num_ctx", spec.numCtx()));
    }
    return body;
  }

  private static Map<String, Object> ask(final Question question) {
    return switch (question) {
      case Question.Choice choice ->
          Map.of(
              "type", "choice",
              "instructions", choice.instructions(),
              "criteria", choice.criteria());
      case Question.YesNo yesNo -> Map.of("type", "noul", "instructions", yesNo.instructions());
      case Question.Score score ->
          Map.of(
              "type", "score",
              "instructions", score.instructions(),
              "criteria", score.levels());
      case Question.Structured _ ->
          throw new IllegalArgumentException(
              "System One cannot answer a structured question; use a chat backend");
    };
  }

  private static Map<String, Answer> parse(
      final JsonNode reply, final Map<String, Question> questions) {
    final Map<String, Answer> answers = new LinkedHashMap<>();
    questions.forEach((name, question) -> {
      final JsonNode node = reply.path("answers").path(name);
      if (node.isMissingNode()) {
        throw new IllegalStateException("System One gave no answer to '" + name + "'");
      }
      answers.put(name, read(question, node));
    });
    return answers;
  }

  private static Answer read(final Question question, final JsonNode node) {
    return switch (question) {
      case Question.Choice _ -> {
        final Map<String, Double> probabilities = new LinkedHashMap<>();
        node.path("probabilities")
            .properties()
            .forEach(entry -> probabilities.put(entry.getKey(), entry.getValue().asDouble(0)));
        yield new Answer.Choice(node.path("choice").asString(""), probabilities);
      }
      case Question.YesNo _ -> new Answer.YesNo(node.path("noul").asDouble(0));
      // a score: a structured question was refused before it was sent
      default -> new Answer.Score(node.path("score").asDouble(0));
    };
  }
}
