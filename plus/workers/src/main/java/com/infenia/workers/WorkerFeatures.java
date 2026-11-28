// SPDX-License-Identifier: AGPL-3.0-only
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.workers;

import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What a worker announced in REGISTER beyond pools and plugin types.
 *
 * @param capabilities optional protocol features it supports
 * @param pluginVersions the api version of each plugin type it runs
 */
public record WorkerFeatures(Set<String> capabilities, Map<String, String> pluginVersions) {

  /** Compresses node channels. */
  public static final String DEFLATE = "deflate";

  /** Sends several messages in one frame. */
  public static final String BATCH = "batch";

  /** Runs fused segments. */
  public static final String SEGMENT = "segment";

  public static WorkerFeatures none() {
    throw new UnsupportedOperationException("not implemented");
  }

  public boolean has(final String capability) {
    throw new UnsupportedOperationException("not implemented");
  }

  public boolean runs(final String pluginType, @Nullable final String localVersion) {
    throw new UnsupportedOperationException("not implemented");
  }

  /* default */ static @Nullable Integer major(@Nullable final String version) {
    throw new UnsupportedOperationException("not implemented");
  }
}
