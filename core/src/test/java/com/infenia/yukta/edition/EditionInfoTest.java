// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.edition;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class EditionInfoTest {

  @Test
  void allFeaturesListsTheCoreOnesThenTheOptionalOnesOnce() {
    final EditionInfo info =
        new EditionInfo(Edition.COMMUNITY, "Apache-2.0", List.of("executions.cursor", "sso"), null);

    assertThat(info.allFeatures())
        .startsWith(EditionInfo.CORE_FEATURES.toArray(String[]::new))
        .endsWith("sso")
        .doesNotHaveDuplicates();
  }
}
