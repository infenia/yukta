// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.worker;

import java.time.Instant;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A worker that is registered with the control plane.
 *
 * @param workerId the worker's own id
 * @param pools the pools it serves (for example {@code default}, {@code gpu})
 * @param pluginTypes the plugin types it is allowed to run
 * @param capacity how many node attempts it runs at once
 * @param usedSlots how many it runs now, as of its last heartbeat
 * @param draining true while it finishes what it runs and takes nothing new (it is stopping)
 * @param registeredAt when it registered
 * @param leaseUntil when it is dropped unless it sends another heartbeat
 * @param quarantinedUntil until when the control plane keeps work away from it because its attempts
 *     keep failing; null when it is not quarantined
 */
public record WorkerInfo(
    String workerId,
    Set<String> pools,
    Set<String> pluginTypes,
    int capacity,
    int usedSlots,
    boolean draining,
    Instant registeredAt,
    Instant leaseUntil,
    @Nullable Instant quarantinedUntil) {

  /** Copies the sets, so the entry cannot be changed from outside. */
  public WorkerInfo {
    pools = Set.copyOf(pools);
    pluginTypes = Set.copyOf(pluginTypes);
  }

  /**
   * A worker that is not quarantined.
   *
   * @param workerId the worker's own id
   * @param pools the pools it serves
   * @param pluginTypes the plugin types it is allowed to run
   * @param capacity how many node attempts it runs at once
   * @param usedSlots how many it runs now, as of its last heartbeat
   * @param draining true while it finishes what it runs and takes nothing new
   * @param registeredAt when it registered
   * @param leaseUntil when it is dropped unless it sends another heartbeat
   */
  public WorkerInfo(
      final String workerId,
      final Set<String> pools,
      final Set<String> pluginTypes,
      final int capacity,
      final int usedSlots,
      final boolean draining,
      final Instant registeredAt,
      final Instant leaseUntil) {
    this(
        workerId,
        pools,
        pluginTypes,
        capacity,
        usedSlots,
        draining,
        registeredAt,
        leaseUntil,
        null);
  }

  /**
   * How many more node attempts the worker can take.
   *
   * @return capacity minus used slots, never negative
   */
  public int freeSlots() {
    return Math.max(0, capacity - usedSlots);
  }
}
