// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.service.worker.PoolDemand;
import com.infenia.yukta.service.worker.PoolLoad;
import com.infenia.yukta.service.worker.WorkerInfo;
import com.infenia.yukta.service.worker.WorkerRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

/** Tests for {@link WorkersController}. */
@NoArgsConstructor
class WorkersControllerTest {

  @Test
  void list_wrapsTheLiveWorkers() {
    final WorkerRegistry registry = mock(WorkerRegistry.class);
    final WorkerInfo info =
        new WorkerInfo(
            "w1",
            Set.of("default"),
            Set.of("HTTP_REQUEST"),
            4,
            1,
            false,
            Instant.EPOCH,
            Instant.EPOCH);
    when(registry.list()).thenReturn(List.of(info));

    StepVerifier.create(new WorkersController(registry, mock(PoolDemand.class)).list())
        .assertNext(response -> {
          assertThat(response.status()).isEqualTo(200);
          assertThat(response.data()).containsExactly(info);
        })
        .verifyComplete();
  }

  @Test
  void pools_listsTheLoadOfEachPoolInOrder() {
    final PoolDemand demand = mock(PoolDemand.class);
    when(demand.pools())
        .thenReturn(List.of(new PoolLoad("a", 0, 1, 4), new PoolLoad("b", 2, 0, 1)));

    StepVerifier.create(new WorkersController(mock(WorkerRegistry.class), demand).pools())
        .assertNext(response -> {
          assertThat(response.status()).isEqualTo(200);
          assertThat(response.data())
              .containsExactly(new PoolLoad("a", 0, 1, 4), new PoolLoad("b", 2, 0, 1));
        })
        .verifyComplete();
  }
}
