// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

class SecretProviderTest {

  @Test
  void theGlobalLookupAsksWithNoCaller() {
    final AtomicReference<SecretContext> asked = new AtomicReference<>();
    final SecretProvider provider =
        (key, context) -> {
          asked.set(context);
          return Mono.just("value-of-" + key);
        };

    assertThat(provider.getSecret("api-key").block()).isEqualTo("value-of-api-key");
    assertThat(asked).hasValue(SecretContext.NONE);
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
