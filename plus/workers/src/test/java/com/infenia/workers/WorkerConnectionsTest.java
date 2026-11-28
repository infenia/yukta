// SPDX-License-Identifier: AGPL-3.0-only
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.workers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.rsocket.RSocketRequester;

class WorkerConnectionsTest {

  @Test
  @DisplayName("[C1] a plain put announces nothing")
  void put_withoutFeatures_announcesNone() {
    final WorkerConnections connections = new WorkerConnections();
    final RSocketRequester requester = mock(RSocketRequester.class);

    connections.put("w1", requester);

    assertThat(connections.find("w1")).contains(requester);
    assertThat(connections.features("w1")).isEqualTo(WorkerFeatures.none());
  }

  @Test
  @DisplayName("[C2] a put keeps what the worker announced")
  void put_withFeatures_returnsThemForTheWorker() {
    final WorkerConnections connections = new WorkerConnections();
    final WorkerFeatures announced =
        new WorkerFeatures(Set.of(WorkerFeatures.BATCH), Map.of("p", "1.0"));

    connections.put("w1", mock(RSocketRequester.class), announced);

    assertThat(connections.features("w1")).isEqualTo(announced);
  }

  @Test
  @DisplayName("[C3] an unknown worker has no connection and no features")
  void find_unknownWorker_isEmpty() {
    final WorkerConnections connections = new WorkerConnections();

    assertThat(connections.find("nobody")).isEmpty();
    assertThat(connections.features("nobody")).isEqualTo(WorkerFeatures.none());
  }

  @Test
  @DisplayName("[C4] removing the current connection forgets it and its features")
  void remove_currentConnection_forgetsWorker() {
    final WorkerConnections connections = new WorkerConnections();
    final RSocketRequester requester = mock(RSocketRequester.class);
    connections.put("w1", requester, new WorkerFeatures(Set.of(WorkerFeatures.SEGMENT), Map.of()));

    connections.remove("w1", requester);

    assertThat(connections.find("w1")).isEmpty();
    assertThat(connections.features("w1")).isEqualTo(WorkerFeatures.none());
  }

  @Test
  @DisplayName("[C5] removing an old connection keeps the reconnected worker")
  void remove_staleConnection_keepsReconnectedWorker() {
    final WorkerConnections connections = new WorkerConnections();
    final RSocketRequester old = mock(RSocketRequester.class);
    final RSocketRequester fresh = mock(RSocketRequester.class);
    final WorkerFeatures announced = new WorkerFeatures(Set.of(WorkerFeatures.DEFLATE), Map.of());
    connections.put("w1", old);
    connections.put("w1", fresh, announced);

    connections.remove("w1", old);

    assertThat(connections.find("w1")).contains(fresh);
    assertThat(connections.features("w1")).isEqualTo(announced);
  }
}
