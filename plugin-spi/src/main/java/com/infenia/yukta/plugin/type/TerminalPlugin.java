// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.type;

import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.Plugin;
import com.infenia.yukta.plugin.core.PluginCategory;
import java.util.Map;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Logic for side-effects.
 *
 * @since 0.1.0
 */
public interface TerminalPlugin extends Plugin {
  @Override
  default PluginCategory getCategory() {
    return PluginCategory.TERMINAL;
  }

  /**
   * Consume the input stream of messages.
   *
   * @param input the input Flux
   * @param config the plugin configuration
   * @return a Mono that completes when all messages are consumed
   */
  Mono<Void> consume(Flux<Message<?>> input, NodeConfig config);

  /**
   * Describes how the run ended at this terminal. The engine adds it to the metadata of the
   * terminal's {@code SUCCEEDED} status event, but only when something reached the terminal, so a
   * supervisor can tell the exit a run took from the exits it did not.
   *
   * @param config the plugin configuration
   * @return extra metadata for the status event; empty by default
   */
  default Map<String, Object> completionMetadata(final NodeConfig config) {
    return Map.of();
  }
}
