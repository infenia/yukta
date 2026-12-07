// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.store;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SecretContextTest {

  @Test
  void noneKnowsNoCaller() {
    assertThat(SecretContext.NONE).isEqualTo(new SecretContext(null, null, null, null));
    assertThat(SecretContext.NONE.tenant()).isNull();
    assertThat(SecretContext.NONE.nodeId()).isNull();
  }

  @Test
  void carriesWhoAsks() {
    final SecretContext context = new SecretContext("acme", "s1", "wf", "n1");

    assertThat(context.tenant()).isEqualTo("acme");
    assertThat(context.sessionId()).isEqualTo("s1");
    assertThat(context.workflowId()).isEqualTo("wf");
    assertThat(context.nodeId()).isEqualTo("n1");
  }
}
