// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.ai;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Which model answers, and how to reach it.
 *
 * @param kind the {@link AiBackend#kind()} that calls the model: {@code openai}, {@code anthropic},
 *     {@code ollama} or {@code systemone}
 * @param model the model name
 * @param baseUrl the endpoint, or {@code null} for the default
 * @param apiKey the API key, or {@code null}
 * @param timeout how long to wait for an answer
 * @param keepAlive for {@code systemone}: how long Ollama keeps the model loaded, such as {@code
 *     30m} or {@code -1}, or {@code null} to leave it to Ollama
 * @param numCtx for {@code systemone}: the context size to load the model with, or {@code null} to
 *     leave it to Ollama
 * @param budget for the chat kinds: what the run may use, or {@code null} for no limit
 * @since 0.1.0
 */
public record ModelSpec(
    String kind,
    String model,
    @Nullable String baseUrl,
    @Nullable String apiKey,
    Duration timeout,
    @Nullable String keepAlive,
    @Nullable Integer numCtx,
    @Nullable Budget budget) {

  /**
   * A spec with no budget, and with Ollama left to decide how long the model stays loaded and how
   * big its context is.
   *
   * @param kind the backend kind
   * @param model the model name
   * @param baseUrl the endpoint, or {@code null} for the default
   * @param apiKey the API key, or {@code null}
   * @param timeout how long to wait for an answer
   */
  public ModelSpec(
      final String kind,
      final String model,
      final @Nullable String baseUrl,
      final @Nullable String apiKey,
      final Duration timeout) {
    this(kind, model, baseUrl, apiKey, timeout, null, null, null);
  }
}
