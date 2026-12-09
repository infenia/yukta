// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.type;

import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.Plugin;
import com.infenia.yukta.plugin.core.PluginCategory;
import reactor.core.publisher.Flux;

/**
 * Logic for transforming, filtering, or splitting data.
 *
 * @since 0.1.0
 */
public interface ProcessorPlugin extends Plugin {
  @Override
  default PluginCategory getCategory() {
    return PluginCategory.PROCESSOR;
  }

  /**
   * Process the input stream of messages.
   *
   * @param input the input Flux
   * @param config the plugin configuration
   * @return the transformed Flux
   */
  Flux<Message<?>> process(Flux<Message<?>> input, NodeConfig config);

  /**
   * How the plugin handles its input. A plugin that batches, groups or compares messages across the
   * stream returns {@link StreamMode#STREAM}; the validator then refuses {@code engine.retry},
   * {@code onError} and {@code elementTimeoutMs} on its nodes, which would call it once per
   * message.
   *
   * @return {@link StreamMode#PER_MESSAGE} unless overridden
   */
  default StreamMode streamMode() {
    return StreamMode.PER_MESSAGE;
  }
}
