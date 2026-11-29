// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.worker;

import java.util.List;

/** Tells how loaded each worker pool is, for autoscaling. */
@FunctionalInterface
public interface PoolDemand {

  /**
   * The load of every pool that has a connected worker.
   *
   * @return the pools, ordered by name
   */
  List<PoolLoad> pools();
}
