// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.plugin.control.TaskStatus;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.session.SessionService;
import com.infenia.yukta.testing.Fixtures;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@NoArgsConstructor
@SuppressWarnings({"PMD.UnitTestShouldIncludeAssert", "PMD.AvoidDuplicateLiterals"})
class ExecutionSearchControllerTest {

  private static final Instant NOON = LocalDateTime.of(2026, 1, 2, 12, 0).toInstant(ZoneOffset.UTC);

  private final SessionService sessions = mock(SessionService.class);
  private final ControlBusGateway controlBus = mock(ControlBusGateway.class);
  private final WebTestClient client =
      WebTestClient.bindToController(new ExecutionSearchController(sessions, controlBus)).build();

  private void history() {
    when(sessions.getSessionIds(anyBoolean())).thenReturn(Flux.just("s1", "s2"));
    when(controlBus.getHistory("s1"))
        .thenReturn(
            Mono.just(
                List.of(
                    Fixtures.summary("a1", "wf", TaskStatus.SUCCESS, NOON, null),
                    Fixtures.summary(
                        "a2", "wf", TaskStatus.FAILURE, NOON.minus(Duration.ofDays(1)), null))));
    when(controlBus.getHistory("s2"))
        .thenReturn(
            Mono.just(
                List.of(
                    Fixtures.summary(
                        "b1", "other", TaskStatus.SUCCESS, NOON.plus(Duration.ofHours(1)), null),
                    Fixtures.summary("b2", "wf", TaskStatus.QUEUED, null, null))));
  }

  @Test
  void internalSessionsAreLeftOutUnlessAsked() {
    history();

    client.get().uri("/api/v1/executions").exchange().expectStatus().isOk();
    verify(sessions).getSessionIds(false);
    client.get().uri("/api/v1/executions?includeInternal=true").exchange().expectStatus().isOk();
    verify(sessions).getSessionIds(true);
  }

  @Test
  void runsOfAllSessions_areMergedNewestFirst_withUnstartedLast() {
    history();

    client
        .get()
        .uri("/api/v1/executions")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items.length()")
        .isEqualTo(4)
        .jsonPath("$.data.items[0].executionId")
        .isEqualTo("b1")
        .jsonPath("$.data.items[0].sessionId")
        .isEqualTo("s2")
        .jsonPath("$.data.items[3].executionId")
        .isEqualTo("b2");
  }

  @Test
  void sessionFiltersAndLimit_narrowTheRuns() {
    history();

    client
        .get()
        .uri("/api/v1/executions?sessionId=s1&status=failure")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items.length()")
        .isEqualTo(1)
        .jsonPath("$.data.items[0].executionId")
        .isEqualTo("a2");
    client
        .get()
        .uri("/api/v1/executions?limit=2")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items.length()")
        .isEqualTo(2);
    // each session gives at most limit runs, and the newest of all still wins
    client
        .get()
        .uri("/api/v1/executions?limit=1")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items.length()")
        .isEqualTo(1)
        .jsonPath("$.data.items[0].executionId")
        .isEqualTo("b1");
    client
        .get()
        .uri("/api/v1/executions?limit=0")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items.length()")
        .isEqualTo(4);
  }

  @Test
  void cursorPagesTheRunsAndTheTotalIsInThePage() {
    history();

    client
        .get()
        .uri("/api/v1/executions?limit=2&cursor=MjphMQ")
        .exchange()
        .expectBody()
        .jsonPath("$.data.total")
        .isEqualTo(4)
        .jsonPath("$.data.items.length()")
        .isEqualTo(2)
        .jsonPath("$.data.items[0].executionId")
        .isEqualTo("a2");
  }

  @Test
  void textFindsRunsByRunWorkflowOrSession_andStatusTakesSeveralValues() {
    history();

    client
        .get()
        .uri("/api/v1/executions?text=OTHER")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items.length()")
        .isEqualTo(1)
        .jsonPath("$.data.items[0].executionId")
        .isEqualTo("b1");
    client
        .get()
        .uri("/api/v1/executions?text=s1")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items.length()")
        .isEqualTo(2);
    client
        .get()
        .uri("/api/v1/executions?status=failure,queued")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items.length()")
        .isEqualTo(2);
  }

  @Test
  void workflowFilter_isAskedOfTheTrackerPerSession() {
    when(sessions.getSessionIds(anyBoolean())).thenReturn(Flux.just("s1"));
    when(controlBus.getHistory("s1", "wf"))
        .thenReturn(
            Mono.just(List.of(Fixtures.summary("a1", "wf", TaskStatus.SUCCESS, NOON, null))));

    client
        .get()
        .uri("/api/v1/executions?workflowId=wf")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items.length()")
        .isEqualTo(1)
        .jsonPath("$.data.items[0].executionId")
        .isEqualTo("a1");
  }

  @Test
  void hitsCarryWhoStartedTheRun() {
    when(sessions.getSessionIds(anyBoolean())).thenReturn(Flux.just("s1"));
    when(controlBus.getHistory("s1"))
        .thenReturn(
            Mono.just(
                List.of(
                    new WorkflowExecutionSummary(
                        "a1",
                        "wf",
                        TaskStatus.SUCCESS,
                        NOON,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "yk check"),
                    Fixtures.summary(
                        "a2",
                        "wf",
                        TaskStatus.SUCCESS,
                        NOON.minus(Duration.ofMinutes(1)),
                        null,
                        null,
                        null,
                        null,
                        null))));

    client
        .get()
        .uri("/api/v1/executions")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items[0].initiator")
        .isEqualTo("yk check")
        .jsonPath("$.data.items[1].initiator")
        .isEmpty();
  }

  @Test
  void hitsCarryNodeProgress() {
    when(sessions.getSessionIds(anyBoolean())).thenReturn(Flux.just("s1"));
    when(controlBus.getHistory("s1"))
        .thenReturn(
            Mono.just(
                List.of(
                    Fixtures.summary(
                        "a1",
                        "wf",
                        TaskStatus.FAILURE,
                        NOON,
                        null,
                        null,
                        null,
                        null,
                        new WorkflowExecutionSummary.Nodes(11, 100, "spotbugs")))));

    client
        .get()
        .uri("/api/v1/executions")
        .exchange()
        .expectBody()
        .jsonPath("$.data.items[0].nodes.done")
        .isEqualTo(11)
        .jsonPath("$.data.items[0].nodes.total")
        .isEqualTo(100)
        .jsonPath("$.data.items[0].nodes.failed")
        .isEqualTo("spotbugs");
  }

  @Test
  void countsRunningAndQueuedNow_andFailuresInTheWindow() {
    final Instant now = Instant.now();
    when(sessions.getSessionIds(anyBoolean())).thenReturn(Flux.just("s1", "s2"));
    when(controlBus.getHistory("s1"))
        .thenReturn(
            Mono.just(
                List.of(
                    Fixtures.summary("r1", "wf", TaskStatus.RUNNING, now, null),
                    Fixtures.summary(
                        "f1", "wf", TaskStatus.FAILURE, now.minus(Duration.ofHours(1)), null),
                    Fixtures.summary(
                        "f2", "wf", TaskStatus.FAILURE, now.minus(Duration.ofHours(30)), null),
                    Fixtures.summary("f3", "wf", TaskStatus.FAILURE, null, null))));
    when(controlBus.getHistory("s2"))
        .thenReturn(
            Mono.just(
                List.of(
                    Fixtures.summary("q1", "wf", TaskStatus.QUEUED, null, null),
                    Fixtures.summary("n1", "wf", null, now, null),
                    Fixtures.summary("e1", "wf", TaskStatus.SUCCESS, now, null))));

    client
        .get()
        .uri("/api/v1/executions/counts")
        .exchange()
        .expectBody()
        .jsonPath("$.data.running")
        .isEqualTo(1)
        .jsonPath("$.data.queued")
        .isEqualTo(1)
        .jsonPath("$.data.failed")
        .isEqualTo(1);
    client
        .get()
        .uri("/api/v1/executions/counts?hours=48")
        .exchange()
        .expectBody()
        .jsonPath("$.data.failed")
        .isEqualTo(2);
  }
}
