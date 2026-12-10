// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.infenia.yukta.model.execution.WorkflowProgress;
import com.infenia.yukta.service.streaming.StatusHistoryCache;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Sinks;

@NoArgsConstructor
class ExecutionStreamsCloseTest {

  @Test
  @SuppressWarnings("unchecked")
  void closeForgetsAStreamThatCannotEnd() {
    final Map<String, Sinks.Many<WorkflowProgress>> sinks = new ConcurrentHashMap<>();
    final ExecutionStreams streams =
        new ExecutionStreams(sinks, mock(StatusHistoryCache.class), _ -> null, _ -> null);
    final Sinks.Many<WorkflowProgress> stuck = mock(Sinks.Many.class);
    doThrow(new Sinks.EmissionException(Sinks.EmitResult.FAIL_NON_SERIALIZED))
        .when(stuck)
        .emitComplete(any());
    sinks.put("e1", stuck);

    streams.close("e1");

    assertThat(sinks).isEmpty();
  }
}
