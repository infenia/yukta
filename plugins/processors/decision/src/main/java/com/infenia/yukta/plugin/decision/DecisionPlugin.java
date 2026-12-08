// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.decision;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.ai.Answer;
import com.infenia.yukta.plugin.ai.DecisionModel;
import com.infenia.yukta.plugin.ai.ModelSpec;
import com.infenia.yukta.plugin.ai.Question;
import com.infenia.yukta.plugin.core.ConfigField;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.PluginTier;
import com.infenia.yukta.plugin.exception.WorkflowExecutionException;
import com.infenia.yukta.plugin.type.ProcessorPlugin;
import com.infenia.yukta.plugin.util.ConfigValidation;
import com.infenia.yukta.plugin.util.MapUtils;
import com.infenia.yukta.plugin.util.RunBudgets;
import com.infenia.yukta.plugin.util.SpelUtils;
import com.infenia.yukta.plugin.util.VariableResolver;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base of the plugins that let a decision model decide or route. A subclass says what to ask
 * ({@link #decide}) and what to do with the answer; this class resolves the model, the state and
 * the output message.
 *
 * <p>A model that cannot answer fails the message with a {@link WorkflowExecutionException}; use
 * the node's {@code engine} policy ({@code retry}, {@code onError}) to retry or route failures.
 */
@SuppressWarnings({
  "PMD.AvoidFieldNameMatchingMethodName",
  "PMD.GodClass",
  "PMD.TooManyMethods",
  "PMD.UseConcurrentHashMap"
})
public abstract class DecisionPlugin implements ProcessorPlugin {

  /** The default backend. */
  private static final String SYSTEM_ONE = "systemone";

  /** The backends a node can name (ADR 0010). */
  private static final List<String> KINDS = List.of(SYSTEM_ONE, "openai", "anthropic", "ollama");

  /** The port of a plugin that does not route. */
  protected static final String PORT_DEFAULT = "default";

  /** Config key: where the model result goes in the message metadata. */
  private static final String INTO = "into";

  /** Config key: expression for what the model is asked about. */
  private static final String STATE = "state";

  /** Value of {@code stateKeep} that keeps the start. */
  private static final String HEAD = "head";

  /** Value of {@code onOverflow} that cuts the state. */
  private static final String TRUNCATE = "truncate";

  /** Config key: most characters of the state the model sees. */
  private static final String MAX_STATE_CHARS = "maxStateChars";

  /** Config key: which part of a state over the cap is kept. */
  private static final String STATE_KEEP = "stateKeep";

  /** Config key: what to do with a state over the cap. */
  private static final String ON_OVERFLOW = "onOverflow";

  /** Config key: the timeout in seconds. */
  private static final String TIMEOUT = "timeout";

  /** Where a local Ollama listens. */
  private static final String LOCAL_OLLAMA = "http://localhost:11434";

  /** Model calls in flight at once when the node does not set {@code concurrency}. */
  private static final int DEFAULT_CONCURRENCY = 16;

  /** Seconds to wait for the model by default. */
  private static final long DEFAULT_TIMEOUT_SECONDS = 30;

  /** Shared JSON mapper. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Asks the model. */
  private final DecisionModel model;

  /** Resolves variable expressions and secrets in the config. */
  private final VariableResolver resolver;

  /**
   * Creates the plugin.
   *
   * @param model asks the model
   * @param resolver resolves variable expressions and secrets in the config
   */
  protected DecisionPlugin(final DecisionModel model, final VariableResolver resolver) {
    this.model = model;
    this.resolver = resolver;
  }

  /**
   * Decides what to do with one message.
   *
   * @param message the message
   * @param config the node configuration
   * @return the message to emit
   */
  protected abstract Mono<Message<?>> decide(Message<?> message, Map<String, Object> config);

  /**
   * Checks the configuration the plugin adds to the common fields.
   *
   * @param config the node configuration
   * @throws IllegalArgumentException if it is invalid
   */
  protected abstract void check(Map<String, Object> config);

  /** A node with a run budget stays on the control plane, which keeps the run's one ledger. */
  @Override
  public boolean requiresControlPlane(final NodeConfig config) {
    return RunBudgets.budgeted(config);
  }

  @Override
  public PluginTier getTier() {
    return PluginTier.SPECIFIC;
  }

  @Override
  public Flux<Message<?>> process(final Flux<Message<?>> input, final NodeConfig config) {
    return input.flatMapSequential(
        message -> decide(message, config),
        ConfigValidation.concurrency(config, DEFAULT_CONCURRENCY));
  }

  @Override
  public Mono<Void> validateConfig(final NodeConfig config) {
    return Mono.fromRunnable(() -> {
      require(config, "model");
      ConfigValidation.concurrency(config, DEFAULT_CONCURRENCY);
      validateStateLimits(config);
      if (!KINDS.contains(backend(config))) {
        throw new IllegalArgumentException(
            "backend '"
                + config.get("backend")
                + "' is not one of "
                + KINDS
                + "; for a chat model, name its provider as the backend");
      }
      if (config.get("provider") != null) {
        throw new IllegalArgumentException(
            "provider is not an option; name the provider as the backend");
      }
      RunBudgets.validate(config);
      check(config);
    });
  }

  private static void validateStateLimits(final Map<String, Object> config) {
    if (config.get(MAX_STATE_CHARS) != null
        && MapUtils.convert(config.get(MAX_STATE_CHARS), Integer.class) < 1) {
      throw new IllegalArgumentException(MAX_STATE_CHARS + " must be at least 1");
    }
    StateText.Keep.parse(string(config, STATE_KEEP, HEAD));
    final String overflow = string(config, ON_OVERFLOW, TRUNCATE);
    if (!TRUNCATE.equals(overflow) && !"fail".equals(overflow)) {
      throw new IllegalArgumentException(ON_OVERFLOW + " must be truncate or fail");
    }
  }

  @Override
  public Duration getDefaultTimeout(final NodeConfig config) {
    return seconds(config).plusSeconds(5);
  }

  /**
   * The fields every decision plugin has.
   *
   * @param into the default metadata key of the result
   * @return the fields
   */
  protected static List<ConfigField> commonFields(final String into) {
    return List.of(
        ConfigField.choice(
            "backend",
            false,
            SYSTEM_ONE,
            "systemone: Ollama System One (calibrated probabilities); the others: a chat model of"
                + " that provider",
            KINDS.toArray(String[]::new)),
        ConfigField.required("model", ConfigField.Type.STRING, "Model name"),
        ConfigField.optional("baseUrl", ConfigField.Type.STRING, null, "Endpoint override"),
        ConfigField.optional(
            "keepAlive",
            ConfigField.Type.STRING,
            null,
            "systemone: how long Ollama keeps the model"),
        ConfigField.optional(
            "numCtx", ConfigField.Type.NUMBER, null, "systemone: context size to load the model"),
        ConfigField.optional("apiKey", ConfigField.Type.SECRET, null, "API key (decrypted:<key>)"),
        ConfigField.optional(
            TIMEOUT, ConfigField.Type.NUMBER, DEFAULT_TIMEOUT_SECONDS, "Timeout in seconds"),
        ConfigField.optional(
            STATE, ConfigField.Type.EXPRESSION, "payload", "Expression for what the model sees"),
        ConfigField.optional(
            MAX_STATE_CHARS,
            ConfigField.Type.NUMBER,
            StateText.MAX,
            "Most characters the model sees (at most " + StateText.MAX + ")"),
        ConfigField.choice(
            STATE_KEEP,
            false,
            HEAD,
            "Which part of a state over the cap is kept",
            HEAD,
            "tail",
            "headTail"),
        ConfigField.choice(
            ON_OVERFLOW,
            false,
            TRUNCATE,
            "truncate: cut a state over the cap; fail: reject the message",
            TRUNCATE,
            "fail"),
        ConfigField.optional(INTO, ConfigField.Type.STRING, into, "Metadata key for the result"),
        ConfigField.optional(
            "budget",
            ConfigField.Type.MAP,
            null,
            "Chat backends: {maxTokens, maxCalls, agent, hardStop} for all calls of one run,"
                + " counted with LLM_CALL and MCP_TOOL_CALL in the run's shared budget"),
        ConfigField.optional(
            ConfigValidation.CONCURRENCY_KEY,
            ConfigField.Type.NUMBER,
            DEFAULT_CONCURRENCY,
            "Model calls in flight at once"));
  }

  /**
   * Asks the model.
   *
   * @param message the message the question is about
   * @param config the node configuration
   * @param state what the model sees
   * @param questions the questions
   * @return the answers by question name
   */
  protected final Mono<Map<String, Answer>> ask(
      final Message<?> message,
      final Map<String, Object> config,
      final String state,
      final Map<String, Question> questions) {
    return Mono.zip(
            resolve(config.get("model"), message),
            resolve(config.get("baseUrl"), message),
            resolve(config.get("apiKey"), message),
            resolve(config.get("keepAlive"), message))
        .flatMap(t ->
            model.answer(
                new ModelSpec(
                    backend(config),
                    t.getT1(),
                    baseUrl(config, t.getT2()),
                    blankToNull(t.getT3()),
                    seconds(config),
                    blankToNull(t.getT4()),
                    numCtx(config),
                    config.get("budget") instanceof final Map<?, ?> budget
                        ? RunBudgets.read(budget)
                        : null),
                state,
                questions))
        .onErrorMap(error ->
            error instanceof WorkflowExecutionException
                ? error
                : new WorkflowExecutionException(
                    "Decision model failed: " + error.getMessage(), error));
  }

  /**
   * What the model is asked about: the {@code state} expression over the message, default the
   * payload.
   *
   * @param message the message
   * @param config the node configuration
   * @return the text
   */
  protected static String state(final Message<?> message, final Map<String, Object> config) {
    final Object expression = config.get(STATE);
    final Object value =
        expression == null || expression.toString().isBlank()
            ? message.payload()
            : SpelUtils.evaluateSync(expression.toString(), message);
    final String text =
        value instanceof final String string ? string : JSON.writeValueAsString(value);
    final int max = maxStateChars(config);
    if (text.length() > max && "fail".equals(string(config, ON_OVERFLOW, TRUNCATE))) {
      throw new WorkflowExecutionException(
          "The state is "
              + text.length()
              + " characters, over maxStateChars "
              + max
              + " (onOverflow is fail)");
    }
    return StateText.truncate(text, max, StateText.Keep.parse(string(config, STATE_KEEP, HEAD)));
  }

  private static int maxStateChars(final Map<String, Object> config) {
    final Object value = config.get(MAX_STATE_CHARS);
    return value == null
        ? StateText.MAX
        : Math.min(StateText.MAX, MapUtils.convert(value, Integer.class));
  }

  /**
   * The message to emit: the input with the model result added to its metadata.
   *
   * @param message the input
   * @param config the node configuration
   * @param into the metadata key to use when the config names none
   * @param result what the model decided
   * @param port the output port
   * @return the output message
   */
  protected static Message<?> emit(
      final Message<?> message,
      final Map<String, Object> config,
      final String into,
      final Object result,
      final String port) {
    final Map<String, Object> metadata = new HashMap<>(message.metadata());
    metadata.put(string(config, INTO, into), result);
    // from() inherits the upstream port, so always stamp one explicitly
    return DefaultMessage.from(message, message.payload())
        .withMetadata(metadata)
        .withSourcePort(port);
  }

  /**
   * Picks an answer of an expected kind.
   *
   * @param answers the model's answers
   * @param name the question
   * @param type the expected kind
   * @param <T> the kind
   * @return the answer
   */
  protected static <T extends Answer> T answer(
      final Map<String, Answer> answers, final String name, final Class<T> type) {
    final Answer answer = answers.get(name);
    if (!type.isInstance(answer)) {
      throw new WorkflowExecutionException("The model gave no usable answer to '" + name + "'");
    }
    return type.cast(answer);
  }

  /**
   * Reads a string option.
   *
   * @param config the node configuration
   * @param key the key
   * @param fallback the value when absent
   * @return the value
   */
  protected static String string(
      final Map<String, Object> config, final String key, final String fallback) {
    final Object value = config.get(key);
    return value == null || value.toString().isBlank() ? fallback : value.toString();
  }

  /**
   * Reads a number option.
   *
   * @param config the node configuration
   * @param key the key
   * @param fallback the value when absent
   * @return the value
   */
  protected static double number(
      final Map<String, Object> config, final String key, final double fallback) {
    final Object value = config.get(key);
    return value == null ? fallback : MapUtils.convert(value, Double.class);
  }

  /**
   * Reads a map option.
   *
   * @param config the node configuration
   * @param key the key
   * @return the map
   * @throws IllegalArgumentException if it is absent or not a map
   */
  protected static Map<String, Object> map(final Map<String, Object> config, final String key) {
    if (config.get(key) instanceof final Map<?, ?> map && !map.isEmpty()) {
      final Map<String, Object> copy = new java.util.LinkedHashMap<>();
      map.forEach((k, v) -> copy.put(String.valueOf(k), v));
      return copy;
    }
    throw new IllegalArgumentException(key + " must be a non-empty map");
  }

  /**
   * Requires a non-blank option.
   *
   * @param config the node configuration
   * @param key the key
   * @throws IllegalArgumentException if it is missing
   */
  protected static void require(final Map<String, Object> config, final String key) {
    if (config.get(key) == null || config.get(key).toString().isBlank()) {
      throw new IllegalArgumentException(key + " is required");
    }
  }

  /** System One has no cloud endpoint; the default is a local Ollama. */
  private static String baseUrl(final Map<String, Object> config, final String configured) {
    final String url = blankToNull(configured);
    return url == null && SYSTEM_ONE.equals(backend(config)) ? LOCAL_OLLAMA : url;
  }

  private static String backend(final Map<String, Object> config) {
    return string(config, "backend", SYSTEM_ONE).trim().toLowerCase(Locale.ROOT);
  }

  private static Duration seconds(final Map<String, Object> config) {
    return Duration.ofSeconds(
        MapUtils.convert(config.getOrDefault(TIMEOUT, DEFAULT_TIMEOUT_SECONDS), Long.class));
  }

  private static Integer numCtx(final Map<String, Object> config) {
    return config.get("numCtx") == null
        ? null
        : MapUtils.convert(config.get("numCtx"), Integer.class);
  }

  private static String blankToNull(final String value) {
    return value.isBlank() ? null : value;
  }

  private Mono<String> resolve(final Object value, final Message<?> message) {
    return value == null
        ? Mono.just("")
        : resolver.resolve(value, message).map(Object::toString).defaultIfEmpty("");
  }
}
