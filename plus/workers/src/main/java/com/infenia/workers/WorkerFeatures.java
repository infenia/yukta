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

  /** Copies the inputs, treating null as empty. */
  public WorkerFeatures {
    capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    pluginVersions = pluginVersions == null ? Map.of() : Map.copyOf(pluginVersions);
  }

  /** Returns features with no capabilities and no plugin versions. */
  public static WorkerFeatures none() {
    return new WorkerFeatures(Set.of(), Map.of());
  }

  /** Returns whether the worker announced the given capability. */
  public boolean has(final String capability) {
    return capabilities.contains(capability);
  }

  /** Returns whether the worker can run the plugin type at the local version (same major). */
  public boolean runs(final String pluginType, @Nullable final String localVersion) {
    final String workerVersion = pluginVersions.get(pluginType);
    if (workerVersion == null || localVersion == null) {
      return true;
    }
    final Integer workerMajor = major(workerVersion);
    final Integer localMajor = major(localVersion);
    if (workerMajor != null && localMajor != null) {
      return workerMajor.equals(localMajor);
    }
    return workerVersion.equals(localVersion);
  }

  /* default */ static @Nullable Integer major(@Nullable final String version) {
    if (version == null) {
      return null;
    }
    int end = 0;
    while (end < version.length() && Character.isDigit(version.charAt(end))) {
      end++;
    }
    return end == 0 ? null : Integer.valueOf(version.substring(0, end));
  }
}
