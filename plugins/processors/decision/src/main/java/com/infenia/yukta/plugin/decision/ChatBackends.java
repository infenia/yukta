// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.decision;

import com.infenia.yukta.plugin.llm.LlmGateway;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The chat decision backends: one per provider of the LLM gateway. */
@Configuration(proxyBeanMethods = false)
public class ChatBackends {

  /** Creates the configuration. */
  public ChatBackends() {
    super();
  }

  /**
   * OpenAI and OpenAI-compatible servers.
   *
   * @param gateway calls the chat models
   * @return the {@code openai} backend
   */
  @Bean
  public ChatDecisionModel openaiDecisionModel(final LlmGateway gateway) {
    return new ChatDecisionModel("openai", gateway);
  }

  /**
   * Anthropic.
   *
   * @param gateway calls the chat models
   * @return the {@code anthropic} backend
   */
  @Bean
  public ChatDecisionModel anthropicDecisionModel(final LlmGateway gateway) {
    return new ChatDecisionModel("anthropic", gateway);
  }

  /**
   * Chat models on Ollama.
   *
   * @param gateway calls the chat models
   * @return the {@code ollama} backend
   */
  @Bean
  public ChatDecisionModel ollamaDecisionModel(final LlmGateway gateway) {
    return new ChatDecisionModel("ollama", gateway);
  }
}
