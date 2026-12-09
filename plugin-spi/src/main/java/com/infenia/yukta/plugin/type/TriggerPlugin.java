// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.type;

import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.Plugin;
import com.infenia.yukta.plugin.core.PluginCategory;
import reactor.core.publisher.Flux;

/**
 * Produces data from an external source.
 *
 * @since 0.1.0
 */
public interface TriggerPlugin extends Plugin {
  @Override
  default PluginCategory getCategory() {
    return PluginCategory.TRIGGER;
  }

  /**
   * Start producing data.
   *
   * @param config the plugin configuration
   * @return a Flux of messages
   */
  Flux<Message<?>> start(NodeConfig config);
}
