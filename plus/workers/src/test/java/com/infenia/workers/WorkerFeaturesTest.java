// SPDX-License-Identifier: AGPL-3.0-only
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.workers;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@NoArgsConstructor
class WorkerFeaturesTest {

  private static final String MAPPER = "MAPPER";

  @Test
  @DisplayName("[T1] has reports announced capabilities")
  void has_announcedDeflateOnly_reportsDeflateYesAndBatchNo() {
    final WorkerFeatures features = new WorkerFeatures(Set.of(WorkerFeatures.DEFLATE), Map.of());

    assertThat(features.has(WorkerFeatures.DEFLATE)).isTrue();
    assertThat(features.has(WorkerFeatures.BATCH)).isFalse();
  }

  @Test
  @DisplayName("[T2] same major runs")
  void runs_sameMajorVersion_returnsTrue() {
    final WorkerFeatures features = new WorkerFeatures(Set.of(), Map.of(MAPPER, "2.3"));

    assertThat(features.runs(MAPPER, "2.9.1")).isTrue();
  }

  @Test
  @DisplayName("[T3] other major does not run")
  void runs_otherMajorVersion_returnsFalse() {
    final WorkerFeatures features = new WorkerFeatures(Set.of(), Map.of(MAPPER, "1.0"));

    assertThat(features.runs(MAPPER, "2.0")).isFalse();
  }

  @Test
  @DisplayName("[T4] unknown version stays eligible")
  void runs_noAnnouncedVersions_returnsTrue() {
    final WorkerFeatures features = new WorkerFeatures(Set.of(), Map.of());

    assertThat(features.runs(MAPPER, "2.0")).isTrue();
  }

  @Test
  @DisplayName("[T5] null inputs become empty")
  void new_nullInputs_becomeEmpty() {
    final WorkerFeatures features = new WorkerFeatures(null, null);

    assertThat(features).isEqualTo(WorkerFeatures.none());
    assertThat(features.has(WorkerFeatures.DEFLATE)).isFalse();
  }

  @Test
  @DisplayName("[T6] unknown local version stays eligible")
  void runs_nullLocalVersion_returnsTrue() {
    final WorkerFeatures features = new WorkerFeatures(Set.of(), Map.of(MAPPER, "1.0"));

    assertThat(features.runs(MAPPER, null)).isTrue();
  }

  @Test
  @DisplayName("[T7] non-numeric versions must match exactly")
  void runs_nonNumericVersions_compareAsText() {
    final WorkerFeatures features = new WorkerFeatures(Set.of(), Map.of(MAPPER, "beta"));

    assertThat(features.runs(MAPPER, "beta")).isTrue();
    assertThat(features.runs(MAPPER, "gamma")).isFalse();
  }

  @Test
  @DisplayName("[T8] numeric worker against non-numeric local version does not run")
  void runs_numericWorkerTextLocal_returnsFalse() {
    final WorkerFeatures features = new WorkerFeatures(Set.of(), Map.of(MAPPER, "2.0"));

    assertThat(features.runs(MAPPER, "v2")).isFalse();
  }

  @Test
  @DisplayName("[T9] major reads the leading digits and rejects text")
  void major_parsesLeadingDigits() {
    assertThat(WorkerFeatures.major(null)).isNull();
    assertThat(WorkerFeatures.major("")).isNull();
    assertThat(WorkerFeatures.major("v1")).isNull();
    assertThat(WorkerFeatures.major("12.4")).isEqualTo(12);
  }
}
