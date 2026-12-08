// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.service.worker.PoolDemand;
import com.infenia.yukta.service.worker.PoolLoad;
import com.infenia.yukta.service.worker.WorkerInfo;
import com.infenia.yukta.service.worker.WorkerRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** The workers connected to the control plane. */
@RegisterReflectionForBinding(PoolLoad.class)
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Workers API", description = "Workers connected to the control plane")
public class WorkersController {

  /** The connected workers. */
  private final WorkerRegistry workers;

  private final PoolDemand poolDemand;

  /**
   * List the connected workers.
   *
   * @return one entry per live worker with its pools, plugin types, capacity and free slots
   */
  @GetMapping("/workers")
  @Operation(
      summary = "List workers",
      description =
          "Lists the workers that are connected and keep their lease, ordered by id, with the"
              + " pools they serve, the plugin types they may run, their capacity and the slots in"
              + " use at their last heartbeat")
  public Mono<ApiResponse<List<WorkerInfo>>> list() {
    return Mono.fromCallable(workers::list)
        .map(list -> ApiResponse.success(200, "Workers retrieved", list));
  }

  /**
   * Lists the load of each worker pool.
   *
   * @return pending, used and free slots per pool
   */
  @GetMapping("/workers/pools")
  @Operation(
      summary = "List worker pool load",
      description =
          "Lists every pool that has a connected worker with the attempts waiting for a slot, the"
              + " slots in use and the free slots that take new attempts, for an autoscaler")
  public Mono<ApiResponse<List<PoolLoad>>> pools() {
    return Mono.fromCallable(poolDemand::pools)
        .map(list -> ApiResponse.success(200, "Worker pools retrieved", list));
  }
}
