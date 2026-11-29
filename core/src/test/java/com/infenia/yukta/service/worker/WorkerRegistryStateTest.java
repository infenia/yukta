// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.worker;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class WorkerRegistryStateTest {

  private final AtomicReference<Instant> now =
      new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final WorkerRegistry registry =
      new WorkerRegistry(
          Duration.ofSeconds(15),
          meters,
          new Clock() {
            @Override
            public ZoneOffset getZone() {
              return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(final ZoneId zone) {
              return this;
            }

            @Override
            public Instant instant() {
              return now.get();
            }
          });

  private static WorkerRegistration worker(final String name, final int capacity) {
    return new WorkerRegistration(name, Set.of("default"), Set.of("HTTP_REQUEST"), capacity);
  }

  @Test
  void quarantine_isRecordedAndSurvivesHeartbeatAndReRegistration() {
    registry.register(worker("w1", 2));
    final Instant until = now.get().plusSeconds(60);

    registry.quarantine("w1", until);
    registry.heartbeat("w1", 1);
    assertThat(registry.find("w1").orElseThrow().quarantinedUntil()).isEqualTo(until);
    assertThat(registry.find("w1").orElseThrow().usedSlots()).isEqualTo(1);

    registry.register(worker("w1", 2));
    assertThat(registry.find("w1").orElseThrow().quarantinedUntil()).isEqualTo(until);
  }

  @Test
  void expiredLease_isNotRenewedByHeartbeat() {
    registry.register(worker("w1", 2));
    now.set(now.get().plusSeconds(60));

    assertThat(registry.heartbeat("w1", 1)).isFalse();
    assertThat(registry.find("w1")).isEmpty();
  }

  @Test
  void removeAndReRegister_replaceTheEntry() {
    registry.register(worker("w1", 2));
    registry.heartbeat("w1", 2);
    registry.register(worker("w1", 8));
    assertThat(registry.find("w1")).hasValueSatisfying(w -> assertThat(w.usedSlots()).isEqualTo(2));
    registry.register(worker("w1", 1));
    assertThat(registry.find("w1")).hasValueSatisfying(w -> assertThat(w.usedSlots()).isEqualTo(1));

    registry.remove("w1");

    assertThat(registry.list()).isEmpty();
    registry.register(worker("w1", 2));
    assertThat(registry.find("w1")).hasValueSatisfying(w -> assertThat(w.usedSlots()).isZero());
  }

  @Test
  void removeOfAnOldRegistration_leavesTheNewOneAlone() {
    final Instant first = registry.register(worker("w1", 2)).registeredAt();
    now.set(now.get().plusSeconds(1));
    final Instant second = registry.register(worker("w1", 2)).registeredAt();

    registry.remove("w1", first);
    assertThat(registry.find("w1")).isPresent();

    registry.remove("w1", second);
    assertThat(registry.find("w1")).isEmpty();
  }

  @Test
  void quarantine_ofAnUnknownWorker_doesNothing() {
    registry.quarantine("none", now.get().plusSeconds(60));

    assertThat(registry.list()).isEmpty();
  }

  @Test
  void workerWithoutQuarantine_hasNoQuarantineTime() {
    assertThat(registry.register(worker("w1", 2)).quarantinedUntil()).isNull();
    assertThat(
            new WorkerInfo(
                "w2", Set.of("a"), Set.of("T"), 1, 0, false, now.get(), now.get().plusSeconds(1)))
        .extracting(WorkerInfo::quarantinedUntil)
        .isNull();
  }

  @Test
  void poolDemand_sumsUsedAndFreeSlotsPerPool_andLeavesDrainingWorkersOutOfFree() {
    registry.register(new WorkerRegistration("w1", Set.of("default", "gpu"), Set.of("A"), 4));
    registry.register(worker("w2", 2));
    registry.register(new WorkerRegistration("w3", Set.of("gpu"), Set.of("A"), 3));
    registry.heartbeat("w1", 1);
    registry.heartbeat("w2", 2);
    registry.heartbeat("w3", 1, true);

    assertThat(new RegistryPoolDemand(registry).pools())
        .containsExactly(new PoolLoad("default", 0, 3, 3), new PoolLoad("gpu", 0, 2, 3));
  }

  @Test
  void poolDemand_withoutWorkers_isEmpty() {
    assertThat(new RegistryPoolDemand(registry).pools()).isEmpty();
  }
}
