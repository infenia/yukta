// SPDX-License-Identifier: AGPL-3.0-only
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.workers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.infenia.yukta.service.leader.SingleServerLeader;
import com.infenia.yukta.service.worker.WorkerRegistration;
import com.infenia.yukta.service.worker.WorkerRegistry;
import com.infenia.yukta.service.worker.WorkerRegistryFixture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.rsocket.RSocketRequester;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

@NoArgsConstructor
@SuppressWarnings({"PMD.AvoidDuplicateLiterals", "PMD.TooManyMethods"})
class WorkerSessionHandlerTest {

  private final WorkerRegistry registry =
      WorkerRegistryFixture.create(Duration.ofSeconds(15), new SimpleMeterRegistry());
  private final WorkerConnections connections = new WorkerConnections();
  private final RSocketRequester requester = mock(RSocketRequester.class);
  private final WorkerSessionHandler handler =
      new WorkerSessionHandler(registry, connections, new SingleServerLeader(), "secret");

  private static WorkerFrame hello(final String token, final String workerId, final int capacity) {
    return WorkerFrame.register(
        token,
        new WorkerRegistration(workerId, Set.of("default"), Set.of("HTTP_REQUEST"), capacity));
  }

  @Test
  void workerWithToken_registersRenewsAndLeavesWithItsStream() {
    final Sinks.Many<WorkerFrame> frames = Sinks.many().unicast().onBackpressureBuffer();

    StepVerifier.create(handler.session(requester, frames.asFlux()))
        .then(() -> frames.tryEmitNext(hello("secret", "w1", 4)))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .then(() -> assertThat(registry.find("w1")).isPresent())
        .then(() -> assertThat(connections.find("w1")).contains(requester))
        .then(() -> frames.tryEmitNext(WorkerFrame.lease(3, false)))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .then(() -> assertThat(registry.find("w1").orElseThrow().usedSlots()).isEqualTo(3))
        .then(frames::tryEmitComplete)
        .verifyComplete();

    assertThat(registry.find("w1")).isEmpty();
    assertThat(connections.find("w1")).isEmpty();
  }

  @Test
  void register_withoutNewFields_storesNoFeatures() {
    final Sinks.Many<WorkerFrame> frames = Sinks.many().unicast().onBackpressureBuffer();
    final WorkerFrame oldHello =
        new WorkerFrame(
            WorkerFrame.Type.REGISTER,
            "secret",
            "w1",
            Set.of("default"),
            Set.of("HTTP_REQUEST"),
            2,
            0,
            false,
            null,
            WorkerFrame.MIN_PROTOCOL);

    StepVerifier.create(handler.session(requester, frames.asFlux()))
        .then(() -> frames.tryEmitNext(oldHello))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .then(() -> assertThat(connections.features("w1")).isEqualTo(WorkerFeatures.none()))
        .then(frames::tryEmitComplete)
        .verifyComplete();
  }

  @Test
  void register_withFeatures_storesThemUntilTheWorkerLeaves() {
    final Sinks.Many<WorkerFrame> frames = Sinks.many().unicast().onBackpressureBuffer();
    final WorkerFeatures announced =
        new WorkerFeatures(Set.of(WorkerFeatures.DEFLATE), Map.of("HTTP_REQUEST", "2.1"));
    final WorkerFrame hello =
        WorkerFrame.register(
            "secret",
            new WorkerRegistration("w1", Set.of("default"), Set.of("HTTP_REQUEST"), 2),
            announced);

    StepVerifier.create(handler.session(requester, frames.asFlux()))
        .then(() -> frames.tryEmitNext(hello))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .then(() -> assertThat(connections.features("w1").has("deflate")).isTrue())
        .then(() -> assertThat(connections.features("w1")).isEqualTo(announced))
        .then(frames::tryEmitComplete)
        .verifyComplete();

    assertThat(connections.features("w1")).isEqualTo(WorkerFeatures.none());
  }

  @Test
  void badTokenOrFirstFrame_isRefusedAndNothingRegistered() {
    StepVerifier.create(handler.session(requester, Flux.just(hello("wrong", "w1", 4))))
        .assertNext(frame -> assertThat(frame.message()).isEqualTo("token refused"))
        .verifyComplete();
    StepVerifier.create(handler.session(requester, Flux.just(hello(null, "w1", 4))))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.REJECT))
        .verifyComplete();
    StepVerifier.create(handler.session(requester, Flux.just(WorkerFrame.lease(0, false))))
        .assertNext(frame -> assertThat(frame.message()).contains("must be REGISTER"))
        .verifyComplete();
    StepVerifier.create(handler.session(requester, Flux.empty()))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.REJECT))
        .verifyComplete();

    assertThat(registry.list()).isEmpty();
  }

  @Test
  void refusedRegistration_isRejectedWithItsReason() {
    StepVerifier.create(handler.session(requester, Flux.just(hello("secret", "w1", 0))))
        .assertNext(frame -> assertThat(frame.message()).contains("capacity"))
        .verifyComplete();
  }

  @Test
  void unexpectedFrame_endsTheSessionWithReject() {
    final Sinks.Many<WorkerFrame> frames = Sinks.many().unicast().onBackpressureBuffer();

    StepVerifier.create(handler.session(requester, frames.asFlux()))
        .then(() -> frames.tryEmitNext(hello("secret", "w1", 2)))
        .expectNextCount(1)
        .then(() -> frames.tryEmitNext(hello("secret", "w1", 2)))
        .assertNext(frame -> assertThat(frame.message()).contains("unexpected REGISTER"))
        .verifyComplete();

    assertThat(registry.find("w1")).isEmpty();
  }

  @Test
  void lapsedLease_isRejectedSoTheWorkerRegistersAgain() {
    final Sinks.Many<WorkerFrame> frames = Sinks.many().unicast().onBackpressureBuffer();

    StepVerifier.create(handler.session(requester, frames.asFlux()))
        .then(() -> frames.tryEmitNext(hello("secret", "w1", 2)))
        .expectNextCount(1)
        .then(() -> registry.remove("w1"))
        .then(() -> frames.tryEmitNext(WorkerFrame.lease(0, false)))
        .assertNext(frame -> assertThat(frame.message()).contains("register again"))
        .verifyComplete();
  }

  @Test
  void theControllerDelegatesToTheHandler() {
    StepVerifier.create(new WorkerController(handler).session(requester, Flux.empty()))
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void frameSetsAreCopiedAndNullSetsBecomeEmpty() {
    final WorkerFrame frame =
        new WorkerFrame(WorkerFrame.Type.ACK, null, null, null, null, 0, 0, false, null, null);

    assertThat(frame.pools()).isEmpty();
    assertThat(frame.pluginTypes()).isEmpty();
  }

  @Test
  void standby_refusesWorkers() {
    final WorkerSessionHandler standby =
        new WorkerSessionHandler(
            registry,
            connections,
            new com.infenia.yukta.service.leader.LeaderElection() {
              @Override
              public boolean isLeader() {
                return false;
              }
            },
            "secret");

    StepVerifier.create(standby.session(requester, Flux.just(hello("secret", "w1", 4))))
        .assertNext(frame -> assertThat(frame.message()).contains("not the leader"))
        .verifyComplete();

    assertThat(registry.list()).isEmpty();
  }

  @Test
  void withWorkerTokens_eachWorkerNeedsItsOwnSecretAndUnlistedOnesAreRefused() {
    final WorkerSessionHandler perWorker =
        new WorkerSessionHandler(
            registry,
            connections,
            new SingleServerLeader(),
            "shared",
            Map.of("w1", "own-1", "w2", "own-2"));

    StepVerifier.create(perWorker.session(requester, Flux.just(hello("own-1", "w1", 4))))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .verifyComplete();
    for (final WorkerFrame refused :
        List.of(
            hello("shared", "w1", 4), // the shared secret no longer works
            hello("own-2", "w1", 4), // another worker's secret
            hello("own-1", "w3", 4), // not listed
            hello(null, "w2", 4))) {
      StepVerifier.create(perWorker.session(requester, Flux.just(refused)))
          .assertNext(frame -> assertThat(frame.message()).contains("token refused"))
          .verifyComplete();
    }
  }

  @Test
  void workerOfOtherProtocol_isRefusedWithReason_includingOneBuiltBeforeTheVersionExisted() {
    // what a worker of the previous release sends: the same frame without "protocol"
    final WorkerFrame old =
        new tools.jackson.databind.ObjectMapper()
            .readValue(
                """
                {"type":"REGISTER","token":"secret","workerId":"w1","pools":["default"],
                 "pluginTypes":["HTTP_REQUEST"],"capacity":4,"usedSlots":0,"draining":false}
                """,
                WorkerFrame.class);

    StepVerifier.create(handler.session(requester, Flux.just(old)))
        .assertNext(frame ->
            assertThat(frame.message())
                .contains("protocol version (none)")
                .contains("upgrade the control plane first"))
        .verifyComplete();
    StepVerifier.create(
            handler.session(
                requester,
                Flux.just(
                    new WorkerFrame(
                        WorkerFrame.Type.REGISTER,
                        "secret",
                        "w1",
                        Set.of(),
                        Set.of(),
                        4,
                        0,
                        false,
                        null,
                        WorkerFrame.PROTOCOL + 1))))
        .assertNext(frame -> assertThat(frame.message()).contains("not supported"))
        .verifyComplete();

    assertThat(registry.list()).isEmpty();
  }

  @Test
  void workerOfThePreviousProtocol_registers_soAnUpgradeCanRoll() {
    final WorkerFrame previous =
        new WorkerFrame(
            WorkerFrame.Type.REGISTER,
            "secret",
            "w1",
            Set.of("default"),
            Set.of("HTTP_REQUEST"),
            4,
            0,
            false,
            null,
            WorkerFrame.MIN_PROTOCOL);
    StepVerifier.create(handler.session(requester, Flux.just(previous)))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .verifyComplete();
    final WorkerFrame tooOld =
        new WorkerFrame(
            WorkerFrame.Type.REGISTER,
            "secret",
            "w2",
            Set.of(),
            Set.of(),
            4,
            0,
            false,
            null,
            WorkerFrame.MIN_PROTOCOL - 1);
    StepVerifier.create(handler.session(requester, Flux.just(tooOld)))
        .assertNext(frame -> assertThat(frame.message()).contains("not supported"))
        .verifyComplete();
  }

  @Test
  void duringTokenRotation_theOldAndTheNewTokenAreBothAccepted() {
    final WorkerSessionHandler rotating =
        new WorkerSessionHandler(
            registry,
            connections,
            new SingleServerLeader(),
            "new-secret, old-secret",
            Map.of("w9", "w9-new,w9-old"));
    final WorkerSessionHandler shared =
        new WorkerSessionHandler(
            registry, connections, new SingleServerLeader(), "new-secret, old-secret");

    for (final String token : List.of("new-secret", "old-secret")) {
      StepVerifier.create(shared.session(requester, Flux.just(hello(token, "w1", 4))))
          .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
          .verifyComplete();
    }
    StepVerifier.create(
            shared.session(requester, Flux.just(hello("new-secret,old-secret", "w1", 4))))
        .assertNext(frame -> assertThat(frame.message()).isEqualTo("token refused"))
        .verifyComplete();
    StepVerifier.create(rotating.session(requester, Flux.just(hello("w9-old", "w9", 4))))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .verifyComplete();
    StepVerifier.create(rotating.session(requester, Flux.just(hello("new-secret", "w9", 4))))
        .assertNext(frame -> assertThat(frame.message()).isEqualTo("token refused"))
        .verifyComplete();
  }

  @Test
  void leaderThatLosesTheLease_rejectsTheNextLeaseAndDropsTheWorker() {
    final java.util.concurrent.atomic.AtomicBoolean leader =
        new java.util.concurrent.atomic.AtomicBoolean(true);
    final WorkerSessionHandler losing =
        new WorkerSessionHandler(registry, connections, leader::get, "secret");
    final Sinks.Many<WorkerFrame> frames = Sinks.many().unicast().onBackpressureBuffer();

    StepVerifier.create(losing.session(requester, frames.asFlux()))
        .then(() -> frames.tryEmitNext(hello("secret", "w1", 4)))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .then(() -> leader.set(false))
        .then(() -> frames.tryEmitNext(WorkerFrame.lease(0, false)))
        .assertNext(frame -> assertThat(frame.message()).contains("not the leader"))
        .verifyComplete();

    assertThat(registry.find("w1")).isEmpty();
    assertThat(connections.find("w1")).isEmpty();
  }
}
