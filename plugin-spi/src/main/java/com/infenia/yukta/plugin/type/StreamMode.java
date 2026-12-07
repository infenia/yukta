// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.type;

/**
 * How a processor handles its input, which decides the node policies it can take. New values may be
 * added within a major version: treat one you do not know as {@link #STREAM}.
 *
 * @since 0.1.0
 */
public enum StreamMode {

  /**
   * Each message is handled on its own, so the engine may call the plugin once per message: what
   * {@code engine.retry}, {@code onError} and {@code elementTimeoutMs} need. The default.
   */
  PER_MESSAGE,

  /**
   * The plugin needs the whole input stream (it batches, groups or compares messages), so it is
   * always called once with every message and the per-message policies are refused.
   */
  STREAM
}
