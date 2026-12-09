// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.edition;

import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * What this build is: its edition, licence and features. The default is {@link Edition#COMMUNITY};
 * the Plus module replaces it. Shown by {@code GET /api/v1/edition} and {@code /actuator/info}.
 *
 * @param edition the edition
 * @param license the SPDX licence expression of the build
 * @param features the optional features present, such as {@code postgres}
 * @param source where the corresponding source can be obtained, or null
 */
public record EditionInfo(
    Edition edition, String license, List<String> features, @Nullable String source) {

  /**
   * What every build of this release can do, by name, so a client switches behaviour on a name
   * instead of comparing versions. Names are only added; one is removed only in a major release.
   */
  public static final List<String> CORE_FEATURES =
      List.of(
          "definitions.schema-version",
          "events.resume",
          "executions.cursor",
          "writes.idempotency-key",
          "writes.if-match");

  /** Copies the feature list. */
  public EditionInfo {
    features = List.copyOf(features);
  }

  /**
   * The features a client can use: {@link #CORE_FEATURES}, then the optional ones of this build.
   *
   * @return the feature names, without duplicates
   */
  public List<String> allFeatures() {
    return Stream.concat(CORE_FEATURES.stream(), features.stream()).distinct().toList();
  }

  /**
   * The Community build.
   *
   * @return the default info
   */
  public static EditionInfo community() {
    return new EditionInfo(Edition.COMMUNITY, "Apache-2.0", List.of(), null);
  }
}
