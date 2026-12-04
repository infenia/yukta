// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

class SecretProviderTest {

  @Test
  void scopedLookupByDefaultIgnoresTheCallerAndReturnsTheGlobalSecret() {
    final AtomicReference<String> asked = new AtomicReference<>();
    final SecretProvider provider =
        key -> {
          asked.set(key);
          return Mono.just("value-of-" + key);
        };

    final String value =
        provider.getSecret("api-key", new SecretContext("t1", "s1", "w1", "n1")).block();

    assertThat(value).isEqualTo("value-of-api-key");
    assertThat(asked).hasValue("api-key");
  }

  @Test
  void noneContextHasNoTenantSessionWorkflowOrNode() {
    assertThat(SecretContext.NONE).isEqualTo(new SecretContext(null, null, null, null));
    assertThat(SecretContext.NONE.tenant()).isNull();
    assertThat(SecretContext.NONE.sessionId()).isNull();
    assertThat(SecretContext.NONE.workflowId()).isNull();
    assertThat(SecretContext.NONE.nodeId()).isNull();
  }
}
