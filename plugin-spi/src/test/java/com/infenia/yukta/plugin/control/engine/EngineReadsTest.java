// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EngineReadsTest {

  @Test
  void noneReadsNothing() {
    assertThat(EngineReads.NONE.executions(null, 10).collectList().block()).isEmpty();
    assertThat(EngineReads.NONE.openInputs(10).collectList().block()).isEmpty();
    assertThat(EngineReads.NONE.logs("e1", 5).collectList().block()).isEmpty();
  }

  @Test
  void defaultReadsAreEmptyUntilAnEngineOverridesThem() {
    assertThat(EngineReads.NONE.held().collectList().block()).isEmpty();
    assertThat(EngineReads.NONE.execution("e1").block()).isNull();
    assertThat(EngineReads.NONE.workflow("s1", "w1").block()).isNull();
    assertThat(EngineReads.NONE.scheduler().block()).isNull();
  }
}
