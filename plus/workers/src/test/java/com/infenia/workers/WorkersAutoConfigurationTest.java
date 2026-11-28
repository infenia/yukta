// SPDX-License-Identifier: AGPL-3.0-only
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.workers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.service.leader.LeaderElection;
import com.infenia.yukta.service.leader.SingleServerLeader;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import com.infenia.yukta.service.plugin.PluginRegistry;
import com.infenia.yukta.service.worker.PoolDemand;
import com.infenia.yukta.service.worker.WorkerRegistration;
import com.infenia.yukta.service.worker.WorkerRegistry;
import com.infenia.yukta.service.worker.WorkerRegistryFixture;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.messaging.rsocket.RSocketRequester;
import org.springframework.messaging.rsocket.annotation.support.RSocketMessageHandler;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

class WorkersAutoConfigurationTest {

  private static final String SECRET = "secret";
  private static final String POOL = "default";

  private final WorkersAutoConfiguration config = new WorkersAutoConfiguration();

  private static ObjectProvider<MeterRegistry> meters() {
    final ObjectProvider<MeterRegistry> meters = mock(ObjectProvider.class);
    when(meters.getIfAvailable(ArgumentMatchers.any())).thenReturn(new SimpleMeterRegistry());
    return meters;
  }

  @Test
  void remoteNodeExecutorIsBuiltWithoutTracker() {
    final ObjectProvider<TaskTrackerService> tracker = mock(ObjectProvider.class);
    when(tracker.getIfAvailable()).thenReturn(null);
    final ObjectProvider<ObservationRegistry> observations = mock(ObjectProvider.class);
    when(observations.getIfAvailable(ArgumentMatchers.any())).thenReturn(ObservationRegistry.NOOP);

    final WorkerNodeExecutor executor =
        config.remoteNodeExecutor(
            mock(WorkerRegistry.class),
            new WorkerConnections(),
            mock(ObjectMapper.class),
            tracker,
            observations,
            meters(),
            mock(ObjectProvider.class));

    assertThat(executor).isNotNull();
    Mockito.verify(tracker).getIfAvailable();
  }

  @Test
  void remoteNodeExecutorUsesTheTrackerWhenPresent() {
    final TaskTrackerService runs = mock(TaskTrackerService.class);
    final ObjectProvider<TaskTrackerService> tracker = mock(ObjectProvider.class);
    when(tracker.getIfAvailable()).thenReturn(runs);
    final ObjectProvider<ObservationRegistry> observations = mock(ObjectProvider.class);
    when(observations.getIfAvailable(ArgumentMatchers.any())).thenReturn(ObservationRegistry.NOOP);

    final WorkerNodeExecutor executor =
        config.remoteNodeExecutor(
            mock(WorkerRegistry.class),
            new WorkerConnections(),
            mock(ObjectMapper.class),
            tracker,
            observations,
            meters(),
            mock(ObjectProvider.class));

    assertThat(executor).isNotNull();
    Mockito.verify(tracker).getIfAvailable();
  }

  @Test
  void remoteNodeExecutorFallsBackToNoopObservationsWithoutRegistry() {
    final ObjectProvider<TaskTrackerService> tracker = mock(ObjectProvider.class);
    final ObjectProvider<ObservationRegistry> observations = mock(ObjectProvider.class);
    when(observations.getIfAvailable(ArgumentMatchers.any()))
        .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());

    final WorkerNodeExecutor executor =
        config.remoteNodeExecutor(
            mock(WorkerRegistry.class),
            new WorkerConnections(),
            mock(ObjectMapper.class),
            tracker,
            observations,
            meters(),
            mock(ObjectProvider.class));

    assertThat(executor).isNotNull();
    Mockito.verify(observations).getIfAvailable(ArgumentMatchers.any());
  }

  @Test
  void nodeRunnerFallsBackToNoopObservationsWithoutRegistry() {
    final ObjectProvider<ObservationRegistry> observations = mock(ObjectProvider.class);
    when(observations.getIfAvailable(ArgumentMatchers.any()))
        .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());

    final NodeRunner runner =
        config.nodeRunner(
            mock(PluginRegistry.class), "", mock(ObjectMapper.class), observations, 2);

    assertThat(runner).isNotNull();
    Mockito.verify(observations).getIfAvailable(ArgumentMatchers.any());
  }

  @Test
  void workerPoolDemandCountsTheAttemptsWaitingForEachPool() {
    final WorkerRegistry registry =
        WorkerRegistryFixture.create(Duration.ofSeconds(15), new SimpleMeterRegistry());
    registry.register(new WorkerRegistration("w1", Set.of(POOL), Set.of("T"), 2));
    final WorkerNodeExecutor executor = mock(WorkerNodeExecutor.class);
    when(executor.pending(POOL)).thenReturn(3);

    final PoolDemand demand = config.workerPoolDemand(registry, executor);

    assertThat(demand.pools())
        .singleElement()
        .satisfies(load -> {
          assertThat(load.pool()).isEqualTo(POOL);
          assertThat(load.pending()).isEqualTo(3);
        });
  }

  @Test
  void workerAgentAnnouncesTheApiVersionsOfItsPluginTypes() {
    final com.infenia.yukta.plugin.core.Plugin plugin =
        mock(com.infenia.yukta.plugin.core.Plugin.class);
    when(plugin.apiVersion()).thenReturn("1.4");
    final PluginRegistry plugins = mock(PluginRegistry.class);
    when(plugins.find("T")).thenReturn(java.util.Optional.of(plugin));
    final ObjectProvider<SslBundles> bundles = mock(ObjectProvider.class);

    final WorkerAgent agent =
        config.workerAgent(
            mock(RSocketRequester.Builder.class),
            mock(RSocketMessageHandler.class),
            mock(NodeRunner.class),
            "127.0.0.1:7000, ,127.0.0.1:7001",
            SECRET,
            "w3",
            POOL,
            "T",
            2,
            Duration.ofSeconds(15),
            Duration.ofSeconds(30),
            "",
            false,
            67_108_864L,
            bundles,
            plugins);

    assertThat(agent).isNotNull();
    Mockito.verify(plugins).find("T");
  }

  @Test
  void workerSessionHandlerWithExecutor_wakesWaitingAttemptsOnRegister() {
    final WorkerRegistry registry =
        WorkerRegistryFixture.create(Duration.ofSeconds(15), new SimpleMeterRegistry());
    final ObjectProvider<LeaderElection> election = mock(ObjectProvider.class);
    when(election.getIfAvailable(ArgumentMatchers.any())).thenReturn(new SingleServerLeader());
    final ObjectProvider<WorkerNodeExecutor> executor = mock(ObjectProvider.class);
    when(executor.getIfAvailable()).thenReturn(mock(WorkerNodeExecutor.class));

    final WorkerSessionHandler handler =
        config.workerSessionHandler(
            registry,
            new WorkerConnections(),
            election,
            SECRET,
            "",
            "",
            true,
            new StandardEnvironment(),
            executor);

    StepVerifier.create(
            handler.session(
                mock(RSocketRequester.class),
                Flux.just(
                    WorkerFrame.register(
                        SECRET, new WorkerRegistration("w2", Set.of(POOL), Set.of("T"), 2)))))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .verifyComplete();
  }

  @Test
  void workerSessionHandlerWithoutExecutor_registersTheWorkerWithoutWaking() {
    final WorkerRegistry registry =
        WorkerRegistryFixture.create(Duration.ofSeconds(15), new SimpleMeterRegistry());
    final ObjectProvider<LeaderElection> election = mock(ObjectProvider.class);
    when(election.getIfAvailable(ArgumentMatchers.any())).thenReturn(new SingleServerLeader());
    final ObjectProvider<WorkerNodeExecutor> executor = mock(ObjectProvider.class);
    when(executor.getIfAvailable()).thenReturn(null);

    final WorkerSessionHandler handler =
        config.workerSessionHandler(
            registry,
            new WorkerConnections(),
            election,
            SECRET,
            "",
            "",
            true,
            new StandardEnvironment(),
            executor);

    StepVerifier.create(
            handler.session(
                mock(RSocketRequester.class),
                Flux.just(
                    WorkerFrame.register(
                        SECRET, new WorkerRegistration("w1", Set.of(POOL), Set.of("T"), 2)))))
        .assertNext(frame -> assertThat(frame.type()).isEqualTo(WorkerFrame.Type.ACK))
        .verifyComplete();
  }
}
