// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;

import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.service.log.ExecutionLogEvent;
import com.infenia.yukta.service.log.InMemoryExecutionLogStore;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import com.infenia.yukta.service.streaming.StatusHistoryCache;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

@SuppressWarnings("PMD.AvoidDuplicateLiterals")
@NoArgsConstructor
class TrackerEventFeedTest {

  @Test
  void events_nodeWorkflowAndLogChanges_arePublishedWithWorkflowId() {
    final ExecutionEventFeed feed = new ExecutionEventFeed();
    final DefaultTaskTrackerService tracker =
        TrackerFactory.tracker(
            Duration.ofSeconds(5),
            mock(StatusHistoryCache.class),
            new InMemoryExecutionLogStore(),
            new SimpleMeterRegistry(),
            ObservationRegistry.NOOP,
            feed);
    tracker.init();
    final List<ExecutionEvent> seen = new CopyOnWriteArrayList<>();
    feed.events().subscribe(seen::add);

    StepVerifier.create(tracker.startWorkflow("e1", "s1", "wf1", List.of("a"))).verifyComplete();
    tracker.emitTaskStatusEvent("e1", "a", "echo", RunStatus.RUNNING, Map.of("k", "v"));
    tracker.emitLogEvent("e1", "a", "hello");
    tracker.emitWorkflowStatusEvent("e1", RunStatus.SUCCEEDED);

    await().atMost(3, TimeUnit.SECONDS).untilAsserted(() -> assertThat(seen).hasSize(3));
    assertThat(seen)
        .anySatisfy(event ->
            assertThat(event)
                .isInstanceOfSatisfying(
                    ExecutionEvent.NodeStatusChanged.class,
                    node -> {
                      assertThat(node.workflowId()).isEqualTo("wf1");
                      assertThat(node.status()).isEqualTo(RunStatus.RUNNING);
                      assertThat(node.metadata()).containsEntry("k", "v");
                    }))
        .anySatisfy(event -> assertThat(event).isInstanceOf(ExecutionEvent.LogLine.class))
        .anySatisfy(event ->
            assertThat(event)
                .isInstanceOfSatisfying(
                    ExecutionEvent.WorkflowStatusChanged.class,
                    workflow -> assertThat(workflow.status()).isEqualTo(RunStatus.SUCCEEDED)));
  }

  @Test
  void refusedTransition_isNotPublished() {
    final ExecutionEventFeed feed = new ExecutionEventFeed();
    final DefaultTaskTrackerService tracker =
        TrackerFactory.tracker(
            Duration.ofSeconds(5),
            mock(StatusHistoryCache.class),
            new InMemoryExecutionLogStore(),
            new SimpleMeterRegistry(),
            ObservationRegistry.NOOP,
            feed);
    tracker.init();
    final List<ExecutionEvent> seen = new CopyOnWriteArrayList<>();
    feed.events().subscribe(seen::add);
    StepVerifier.create(tracker.startWorkflow("e3", "s1", "wf1", List.of("a", "b")))
        .verifyComplete();

    tracker.emitTaskStatusEvent("e3", "a", "echo", RunStatus.FAILED, Map.of());
    tracker.emitTaskStatusEvent("e3", "a", "echo", RunStatus.RUNNING, Map.of()); // late
    tracker.emitTaskStatusEvent("e3", "b", "echo", RunStatus.RUNNING, Map.of()); // a marker

    await()
        .atMost(3, TimeUnit.SECONDS)
        .untilAsserted(() ->
            assertThat(seen)
                .anySatisfy(e ->
                    assertThat(e)
                        .isInstanceOfSatisfying(
                            ExecutionEvent.NodeStatusChanged.class,
                            n -> assertThat(n.nodeId()).isEqualTo("b"))));
    assertThat(seen)
        .filteredOn(ExecutionEvent.NodeStatusChanged.class::isInstance)
        .map(ExecutionEvent.NodeStatusChanged.class::cast)
        .filteredOn(n -> "a".equals(n.nodeId()))
        .extracting(ExecutionEvent.NodeStatusChanged::status)
        .containsExactly(RunStatus.FAILED);
  }

  @Test
  void secondEndOfRun_isIgnored() {
    final InMemoryExecutionLogStore log = new InMemoryExecutionLogStore();
    final DefaultTaskTrackerService tracker =
        TrackerFactory.tracker(
            Duration.ofSeconds(5),
            mock(StatusHistoryCache.class),
            log,
            new SimpleMeterRegistry(),
            ObservationRegistry.NOOP,
            new ExecutionEventFeed());
    tracker.init();
    StepVerifier.create(tracker.startWorkflow("e2", "s1", "wf1", List.of("a"))).verifyComplete();

    tracker.emitWorkflowStatusEvent("e2", RunStatus.CANCELLED);
    tracker.emitWorkflowStatusEvent("e2", RunStatus.CANCELLED);

    await()
        .atMost(3, TimeUnit.SECONDS)
        .untilAsserted(() ->
            assertThat(log.readAll().collectList().block())
                .filteredOn(e -> e.type() == ExecutionLogEvent.Type.RUN_FINISHED)
                .extracting(ExecutionLogEvent::status)
                .containsExactly("CANCELLED"));
  }

  @Test
  void deposedLeader_endOfRunIsSkippedNotWritten() {
    final InMemoryExecutionLogStore log = new InMemoryExecutionLogStore();
    final java.util.concurrent.atomic.AtomicBoolean leader =
        new java.util.concurrent.atomic.AtomicBoolean(true);
    final DefaultTaskTrackerService tracker =
        TrackerFactory.tracker(
            Duration.ofSeconds(5),
            mock(StatusHistoryCache.class),
            log,
            new SimpleMeterRegistry(),
            ObservationRegistry.NOOP,
            new ExecutionEventFeed());
    tracker.setLeaderElection(
        new com.infenia.yukta.service.leader.LeaderElection() {
          @Override
          public boolean isLeader() {
            return leader.get();
          }
        });
    tracker.init();
    StepVerifier.create(tracker.startWorkflow("e3", "s1", "wf1", List.of("a"))).verifyComplete();

    leader.set(false);
    tracker.emitWorkflowStatusEvent("e3", RunStatus.CANCELLED);

    await()
        .atMost(3, TimeUnit.SECONDS)
        .untilAsserted(() ->
            assertThat(tracker.getProgressByExecutionId("e3").status().isTerminal()).isTrue());
    assertThat(log.forExecution("e3").collectList().block())
        .extracting(ExecutionLogEvent::type)
        .doesNotContain(ExecutionLogEvent.Type.RUN_FINISHED);
  }

  @Test
  void pausingRun_publishesNothingToTheFeed_soSupervisorNeverSeesItsOwnPause() {
    final ExecutionEventFeed feed = new ExecutionEventFeed();
    final DefaultTaskTrackerService tracker =
        TrackerFactory.tracker(
            Duration.ofSeconds(5),
            mock(StatusHistoryCache.class),
            new InMemoryExecutionLogStore(),
            new SimpleMeterRegistry(),
            ObservationRegistry.NOOP,
            feed);
    tracker.init();
    final List<ExecutionEvent> seen = new CopyOnWriteArrayList<>();
    feed.events().subscribe(seen::add);
    StepVerifier.create(tracker.startWorkflow("e3", "s1", "wf1", List.of("a"))).verifyComplete();

    tracker.emitControlStateEvent("e3", com.infenia.yukta.model.execution.RunControlState.PAUSED);
    tracker.emitLogEvent("e3", "a", "marker");

    // the log line is the only event: it arrives after the pause was applied
    await().atMost(3, TimeUnit.SECONDS).untilAsserted(() -> assertThat(seen).hasSize(1));
    assertThat(seen.get(0)).isInstanceOf(ExecutionEvent.LogLine.class);
  }
}
