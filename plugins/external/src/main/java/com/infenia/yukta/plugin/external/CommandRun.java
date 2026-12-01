// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.external;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.core.PluginLogSink;
import com.infenia.yukta.plugin.core.WorkflowContext;
import com.infenia.yukta.plugin.input.InputIdentity;
import com.infenia.yukta.plugin.process.ProcessExecutionResult;
import com.infenia.yukta.plugin.process.ProcessExecutionSpec;
import com.infenia.yukta.plugin.process.ProcessExecutorGateway;
import com.infenia.yukta.plugin.util.VariableResolver;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs a command plugin for one message: the message envelope v1 on stdin, stderr to the node's
 * log, stdout as output objects (one per line), a non-zero exit fails the message. Only the
 * configuration fields the manifest declares are sent, resolved for the message ({@code ${...}} and
 * {@code decrypted:} secrets), so a secret travels on stdin only.
 *
 * <p>A failure can say whether it is worth another attempt: an {@code error} output line (retryable
 * only when it says so) or the exit code {@value #EXIT_INVALID_INPUT} fail with an {@link
 * IllegalArgumentException}, which the node's retry policy does not retry; any other non-zero exit,
 * {@value #EXIT_TEMPFAIL} included, and a retryable error fail with an {@link
 * IllegalStateException}, which it does.
 */
@SuppressWarnings({
  "PMD.TooManyMethods", // one run: resolve, start, check, parse
  "PMD.UseConcurrentHashMap" // maps local to one message
})
/* default */ final class CommandRun implements PluginRun {

  /** The exit code of a plugin that refuses its input: the message fails without a retry. */
  /* default */ static final int EXIT_INVALID_INPUT = 2;

  /** The exit code of a temporary failure ({@code EX_TEMPFAIL}): the message may be retried. */
  /* default */ static final int EXIT_TEMPFAIL = 75;

  private static final String STDERR = "stderr";
  private static final String BINARY = "$binary";
  private static final String ERROR = "error";

  private final PluginManifest manifest;
  private final ProcessExecutorGateway gateway;
  private final VariableResolver resolver;
  private final JsonMapper json;
  private final WireSchemas schemas;
  private final OutputLimits limits;
  private final Containers containers;

  /**
   * What a plugin may write to stdout for one message.
   *
   * @param maxBytes the most bytes; more fails the message
   * @param maxOutputs the most output objects; more fails the message
   */
  /* default */ record OutputLimits(long maxBytes, int maxOutputs) {}

  /* default */ CommandRun(
      final PluginManifest manifest,
      final ProcessExecutorGateway gateway,
      final VariableResolver resolver,
      final JsonMapper json,
      final WireSchemas schemas,
      final OutputLimits limits,
      final Containers containers) {
    this.manifest = manifest;
    this.gateway = gateway;
    this.resolver = resolver;
    this.json = json;
    this.schemas = schemas;
    this.limits = limits;
    this.containers = containers;
  }

  /**
   * Runs the plugin for a message and returns its output messages.
   *
   * @param message the input
   * @param config the node configuration
   * @return the output messages, in the order the plugin wrote them
   */
  @Override
  public Flux<Message<?>> outputs(final Message<?> message, final Map<String, Object> config) {
    return run(message, config).flatMapIterable(result -> parse(message, result));
  }

  /**
   * Runs the plugin for a message; its stdout is not read (a terminal).
   *
   * @param message the input
   * @param config the node configuration
   * @return completes when the plugin exited with 0
   */
  @Override
  public Mono<Void> consume(final Message<?> message, final Map<String, Object> config) {
    return run(message, config).then();
  }

  private Mono<ProcessExecutionResult> run(
      final Message<?> message, final Map<String, Object> config) {
    final @Nullable String container =
        manifest.image().isEmpty() ? null : Containers.name(manifest.type());
    final Mono<ProcessExecutionResult> result =
        manifest
            .resolve(resolver, message, config)
            .flatMap(resolved ->
                Mono.deferContextual(ctx ->
                    gateway.executeInstalled(
                        spec(message, resolved, container, ctx),
                        stderrOnly(
                            ctx.<PluginLogSink>getOrEmpty(WorkflowContext.LOG_SINK_KEY)
                                .orElse(PluginLogSink.NOOP)))));
    return (container == null ? result : removedWhenStopped(result, container))
        .flatMap(this::requireSuccess);
  }

  /**
   * Stopping the container CLI on a timeout or a cancel can leave the container running, so it is
   * removed by name then.
   */
  private Mono<ProcessExecutionResult> removedWhenStopped(
      final Mono<ProcessExecutionResult> result, final String container) {
    return result
        .flatMap(
            r -> r.timedOut() ? containers.remove(container, gateway).thenReturn(r) : Mono.just(r))
        .doOnCancel(() -> containers.remove(container, gateway).subscribe());
  }

  private ProcessExecutionSpec spec(
      final Message<?> message,
      final Map<String, Object> config,
      final @Nullable String container,
      final ContextView ctx) {
    final Map<String, Object> msg = new LinkedHashMap<>();
    msg.put("id", message.id());
    if (message.traceId() != null) {
      msg.put("traceId", message.traceId());
    }
    msg.put("metadata", message.metadata());
    msg.put(
        "payload",
        message.payload() instanceof byte[] bytes
            ? Map.of(BINARY, Base64.getEncoder().encodeToString(bytes))
            : message.payload());
    final Map<String, Object> envelope = new LinkedHashMap<>();
    envelope.put("apiVersion", "yukta/message/v1");
    envelope.put("config", config);
    envelope.put("context", context(message, ctx));
    envelope.put("message", msg);
    return ProcessExecutionSpec.builder()
        .command(container == null ? manifest.command() : containers.run(manifest, container))
        .env(container == null ? Map.of() : Containers.clientEnv())
        .workingDir(manifest.dir().toString())
        .timeoutSeconds(Math.max(1L, (manifest.timeout().toMillis() + 999) / 1000))
        .stdin(json.writeValueAsString(envelope))
        .captureStderr(true)
        .maxOutputBytes(limits.maxBytes())
        .build();
  }

  /**
   * Where the message runs; a key the context does not hold (a test, a direct call) is left out.
   */
  private Map<String, Object> context(final Message<?> message, final ContextView ctx) {
    final Map<String, Object> context = new LinkedHashMap<>();
    for (final String key :
        List.of(
            InputIdentity.EXECUTION_ID_KEY,
            InputIdentity.SESSION_ID_KEY,
            InputIdentity.WORKFLOW_ID_KEY,
            InputIdentity.NODE_ID_KEY)) {
      ctx.getOrEmpty(key).ifPresent(value -> context.put(key, value.toString()));
    }
    context.put("attempt", message.retryCount());
    context.put("deadline", Instant.now().plus(manifest.timeout()).toString());
    return context;
  }

  /** The node's log gets the plugin's stderr; stdout is output, which may hold anything. */
  private static PluginLogSink stderrOnly(final PluginLogSink sink) {
    return (stream, line, level) -> {
      if (STDERR.equals(stream)) {
        sink.line(stream, line, level);
      }
    };
  }

  private Mono<ProcessExecutionResult> requireSuccess(final ProcessExecutionResult result) {
    if (result.timedOut()) {
      return Mono.error(refused("timed out after " + manifest.timeout()));
    }
    if (result.exitCode() != 0) {
      final RuntimeException reported = reportedError(result);
      if (reported != null) {
        return Mono.error(reported);
      }
      final String what = "exited with code " + result.exitCode();
      return Mono.error(result.exitCode() == EXIT_INVALID_INPUT ? fatal(what) : refused(what));
    }
    if (result.outputTruncated()) {
      return Mono.error(refused("wrote more than " + limits.maxBytes() + " bytes"));
    }
    return Mono.just(result);
  }

  private List<Message<?>> parse(final Message<?> original, final ProcessExecutionResult result) {
    final List<String> lines =
        result.stdoutLines().stream().filter(line -> !line.isBlank()).toList();
    if (lines.size() > limits.maxOutputs()) {
      throw refused("wrote " + lines.size() + " outputs, more than " + limits.maxOutputs());
    }
    final RuntimeException reported = reportedError(result);
    if (reported != null) {
      throw reported;
    }
    final List<Message<?>> outputs = new ArrayList<>(lines.size());
    for (final String line : lines) {
      outputs.add(output(original, line));
    }
    return outputs;
  }

  @SuppressWarnings("unchecked")
  private Message<?> output(final Message<?> original, final String line) {
    final Object doc;
    try {
      doc = json.readValue(line, Object.class);
    } catch (final JacksonException e) {
      throw refused("wrote a line that is not JSON", e);
    }
    final String refusal = schemas.outputRefusal(doc);
    if (refusal != null) {
      throw refused("wrote an invalid output: " + refusal);
    }
    final Map<String, Object> out = (Map<String, Object>) doc;
    final String port = (String) out.getOrDefault("port", manifest.ports().get(0));
    if (!manifest.ports().contains(port)) {
      throw refused("wrote to port '" + port + "', not one of " + manifest.ports());
    }
    final Map<String, Object> metadata = new HashMap<>(original.metadata());
    metadata.putAll((Map<String, Object>) out.getOrDefault("metadata", Map.of()));
    final Message<?> message =
        DefaultMessage.from(original, decodeBinary(out.get("payload"))).withMetadata(metadata);
    return message.withSourcePort(port);
  }

  /** A payload {@code {"$binary": "<base64>", ...}} becomes bytes; anything else is kept. */
  private Object decodeBinary(final Object payload) {
    if (payload instanceof Map<?, ?> map && map.get(BINARY) instanceof String text) {
      try {
        return Base64.getDecoder().decode(text);
      } catch (final IllegalArgumentException e) {
        throw refused("wrote a $binary payload that is not base64", e);
      }
    }
    return payload;
  }

  /**
   * The failure of the first {@code error} line on stdout, if any; lines that are not JSON objects
   * are skipped here (the output check refuses them on success).
   */
  @SuppressWarnings("unchecked")
  private @Nullable RuntimeException reportedError(final ProcessExecutionResult result) {
    for (final String line : result.stdoutLines()) {
      if (!line.contains("\"" + ERROR + "\"")) {
        continue;
      }
      final Object doc;
      try {
        doc = json.readValue(line, Object.class);
      } catch (final JacksonException e) {
        continue;
      }
      if (doc instanceof Map<?, ?> map
          && map.get(ERROR) instanceof Map<?, ?>
          && schemas.outputRefusal(doc) == null) {
        final Map<String, Object> error = (Map<String, Object>) map.get(ERROR);
        final Object code = error.get("code");
        final String what =
            "failed" + (code == null ? "" : " [" + code + "]") + ": " + error.get("message");
        return Boolean.TRUE.equals(error.get("retryable")) ? refused(what) : fatal(what);
      }
    }
    return null;
  }

  /** A failure the node's retry policy does not retry. */
  private IllegalArgumentException fatal(final String what) {
    return new IllegalArgumentException("Plugin " + manifest.type() + " " + what);
  }

  private IllegalStateException refused(final String what) {
    return new IllegalStateException("Plugin " + manifest.type() + " " + what);
  }

  private IllegalStateException refused(final String what, final Throwable cause) {
    return new IllegalStateException("Plugin " + manifest.type() + " " + what, cause);
  }
}
