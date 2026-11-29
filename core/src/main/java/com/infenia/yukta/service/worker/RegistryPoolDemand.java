// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.worker;

import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Pool load from the connected workers alone: it knows no queue, so nothing is pending. A control
 * plane with workers wraps it to add the attempts that wait.
 */
@Component
public class RegistryPoolDemand implements PoolDemand {

  private final WorkerRegistry registry;

  /**
   * Creates the demand over the registry.
   *
   * @param registry the workers that are connected
   */
  public RegistryPoolDemand(final WorkerRegistry registry) {
    this.registry = registry;
  }

  @Override
  public List<PoolLoad> pools() {
    final List<WorkerInfo> workers = registry.list();
    return workers.stream()
        .flatMap(info -> info.pools().stream())
        .distinct()
        .sorted()
        .map(pool -> load(pool, workers))
        .toList();
  }

  private static PoolLoad load(final String pool, final List<WorkerInfo> workers) {
    final List<WorkerInfo> serving =
        workers.stream().filter(info -> info.pools().contains(pool)).toList();
    return new PoolLoad(
        pool,
        0,
        serving.stream().mapToInt(WorkerInfo::usedSlots).sum(),
        serving.stream().filter(info -> !info.draining()).mapToInt(WorkerInfo::freeSlots).sum());
  }
}
