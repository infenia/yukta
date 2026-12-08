// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.request;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** Tests for {@link WorkflowStartRequest}. */
@NoArgsConstructor
class WorkflowStartRequestTest {

  @Test
  void missingPayloadIsEmpty() {
    assertThat(new WorkflowStartRequest(null, null, null).payload()).isEmpty();
  }

  @Test
  void payloadIsCopied() {
    final Map<String, Object> source = new ConcurrentHashMap<>(Map.of("message", "hi"));
    final WorkflowStartRequest request = new WorkflowStartRequest(source, null, null);
    source.put("later", "x");

    assertThat(request.payload()).containsOnlyKeys("message");
  }
}
