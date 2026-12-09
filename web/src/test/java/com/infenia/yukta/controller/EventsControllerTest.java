// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.Principal;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.input.Audience;
import com.infenia.yukta.plugin.input.InputKind;
import com.infenia.yukta.plugin.input.InputRequest;
import com.infenia.yukta.plugin.input.InputRequestSpec;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.plugin.input.InputState;
import com.infenia.yukta.plugin.input.TimeoutAction;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

/** Tests for the behaviour described by {@link EventsController}. */
@NoArgsConstructor
@SuppressWarnings({
  "PMD.AvoidDuplicateLiterals",
  "PMD.ExcessiveImports",
  "PMD.TooManyMethods",
  "PMD.TooManyStaticImports"
})
class EventsControllerTest {

  /** Answers which runs lie within a tree, for the tree filter. */
  private final TaskTrackerService tracker = mock(TaskTrackerService.class);

  /** Envelope type of a workflow status change. */
  private static final String WORKFLOW_STATUS = "WorkflowStatusChanged";

  /** A reader is done when nothing arrives for this long; load only makes the test slower. */
  private static final Duration IDLE = Duration.ofSeconds(1);

  private static final Duration FIRST_EVENT_DEADLINE = Duration.ofSeconds(30);

  @BeforeEach
  void everyRunIsItsOwnRoot() {
    when(tracker.lineage(anyString()))
        .thenAnswer(call -> new TaskTrackerService.Lineage(call.getArgument(0), 0));
  }

  private static ExecutionEvent workflow(final String executionId, final String status) {
    return new ExecutionEvent.WorkflowStatusChanged(
        executionId, "s", "wf", RunStatus.valueOf(status), Instant.now());
  }

  private static ExecutionEvent control(final String executionId) {
    return new ExecutionEvent.ControlOutcome(
        executionId, null, null, "PauseWorkflowCommand", "rules", true, null, Instant.now());
  }

  /** The feed drops what it publishes before a reader subscribed: publish only after one did. */
  private static void awaitSubscribed(final ExecutionEventFeed feed) {
    Flux.interval(Duration.ofMillis(1))
        .takeUntil(tick -> feed.subscriberCount() > 0)
        .blockLast(Duration.ofSeconds(10));
  }

  private List<EventsController.Envelope> collect(
      final ExecutionEventFeed feed,
      final String executionId,
      final String type,
      final String severity) {
    return collect(feed, executionId, false, type, severity);
  }

  private List<EventsController.Envelope> collect(
      final ExecutionEventFeed feed,
      final String executionId,
      final boolean tree,
      final String type,
      final String severity) {
    final Flux<ServerSentEvent<EventsController.Envelope>> stream =
        new EventsController(feed, tracker).stream(executionId, tree, type, severity, null);
    final var received =
        stream
            .filter(event -> event.data() != null)
            .map(ServerSentEvent::data)
            .timeout(IDLE, Flux.empty())
            .collectList()
            .toFuture();
    Flux.just(
            workflow("e1", "RUNNING"),
            control("e1"),
            workflow("e2", "RUNNING"),
            workflow("e1", "SUCCEEDED"),
            workflow("e3", "FAILED"))
        .doOnSubscribe(subscription -> awaitSubscribed(feed))
        .subscribe(feed::publish);
    return received.join();
  }

  @Test
  void stream_noFilter_deliversEveryEventWithItsType() {
    final var events = collect(new ExecutionEventFeed(), null, null, null);

    assertThat(events)
        .extracting(EventsController.Envelope::type)
        .containsExactly(
            WORKFLOW_STATUS, "ControlOutcome", WORKFLOW_STATUS, WORKFLOW_STATUS, WORKFLOW_STATUS);
    assertThat(events).extracting(EventsController.Envelope::v).containsOnly(1);
  }

  @Test
  void stream_carriesTheSeverityOfEachEvent() {
    final var events = collect(new ExecutionEventFeed(), null, null, null);

    assertThat(events)
        .extracting(EventsController.Envelope::severity)
        .containsExactly(
            EventSeverity.INFO,
            EventSeverity.INFO,
            EventSeverity.INFO,
            EventSeverity.INFO,
            EventSeverity.ERROR);
  }

  @Test
  void stream_withMinimumSeverity_dropsEverythingBelowIt() {
    final var events = collect(new ExecutionEventFeed(), null, null, "warn");

    assertThat(events).extracting(envelope -> envelope.event().executionId()).containsExactly("e3");
  }

  @Test
  void stream_withUnknownSeverity_isRejected() {
    final var controller = new EventsController(new ExecutionEventFeed(), tracker);

    assertThatThrownBy(() -> controller.stream(null, false, null, "loud", null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("loud");
  }

  @Test
  void stream_filteredByExecutionAndType_deliversOnlyMatches() {
    final var events = collect(new ExecutionEventFeed(), "e1", "workflowstatuschanged", null);

    assertThat(events)
        .extracting(envelope -> envelope.event().executionId())
        .containsExactly("e1", "e1");
  }

  @Test
  void stream_withTree_alsoDeliversTheEventsOfTheRunsTheExecutionStarted() {
    when(tracker.isWithin(anyString(), anyString())).thenReturn(false);
    when(tracker.isWithin("e2", "e1")).thenReturn(true);

    final var events = collect(new ExecutionEventFeed(), "e1", true, null, null);

    assertThat(events)
        .extracting(envelope -> envelope.event().executionId())
        .containsExactly("e1", "e1", "e2", "e1");
  }

  @Test
  void stream_carriesTheRootAndDepthOfTheEventsRun() {
    when(tracker.lineage("e2")).thenReturn(new TaskTrackerService.Lineage("e1", 2));

    final var events = collect(new ExecutionEventFeed(), null, null, null);

    assertThat(events)
        .extracting(
            envelope -> envelope.event().executionId(),
            EventsController.Envelope::rootExecutionId,
            EventsController.Envelope::depth)
        .contains(tuple("e1", "e1", 0), tuple("e2", "e1", 2));
  }

  @Test
  void stream_withTree_leavesOutEventsOfNoRun() {
    final var feed = new ExecutionEventFeed();
    final var received =
        new EventsController(feed, tracker)
            .stream("e1", true, null, null, null)
                .filter(event -> event.data() != null)
                .map(ServerSentEvent::data)
                .timeout(IDLE, Flux.empty())
                .collectList()
                .toFuture();
    Flux.just(new ExecutionEvent.EventsMissed(3, Instant.now()), workflow("e1", "SUCCEEDED"))
        .doOnSubscribe(subscription -> awaitSubscribed(feed))
        .subscribe(feed::publish);

    assertThat(received.join())
        .extracting(envelope -> envelope.event().executionId())
        .containsExactly("e1");
  }

  @Test
  void stream_withoutTree_leavesTheRunsTheExecutionStartedOut() {
    final var events = collect(new ExecutionEventFeed(), "e1", false, null, null);

    assertThat(events).extracting(envelope -> envelope.event().executionId()).containsOnly("e1");
    verify(tracker, never()).isWithin(anyString(), anyString());
  }

  /** A request as the input events carry it. */
  private static InputRequest inputRequest() {
    final InputRequestSpec spec =
        new InputRequestSpec(
            "k",
            InputKind.TEXT,
            "Which way?",
            Map.of(),
            List.of(),
            null,
            InputRisk.LOW,
            Audience.CURRENT_TIER,
            Duration.ofMinutes(5),
            TimeoutAction.FAIL,
            null,
            null,
            "TEST");
    return new InputRequest(
        "r1",
        "k",
        "s",
        "wf",
        "e1",
        "n",
        spec,
        InputState.OPEN,
        0,
        "default",
        List.of(),
        null,
        null,
        Instant.now(),
        Instant.now());
  }

  private List<String> typesDelivered(final String type) {
    final var feed = new ExecutionEventFeed();
    final var received =
        new EventsController(feed, tracker)
            .stream(null, false, type, null, null)
                .mapNotNull(ServerSentEvent::data)
                .map(EventsController.Envelope::type)
                // A stalled runner must not end the wait before the first event (#1904).
                .timeout(
                    Flux.interval(FIRST_EVENT_DEADLINE),
                    _ -> Flux.interval(IDLE),
                    Flux.<String>empty())
                .collectList()
                .toFuture();
    final Instant now = Instant.now();
    Flux.just(
            workflow("e1", "RUNNING"),
            new ExecutionEvent.InputRequested(inputRequest(), now),
            new ExecutionEvent.InputEscalated(inputRequest(), "why", now),
            new ExecutionEvent.InputAnswered(
                "e1", "s", "wf", "r1", new Principal(Principal.Kind.HUMAN, "ann"), "ok", now),
            new ExecutionEvent.InputExpired("e1", "s", "wf", "r1", now),
            new ExecutionEvent.InputCancelled("e1", "s", "wf", "r1", "run-ended", now))
        .doOnSubscribe(subscription -> awaitSubscribed(feed))
        .subscribe(feed::publish);
    return received.join();
  }

  @Test
  void stream_withEachInputType_deliversThatTypeOnly() {
    for (final String type :
        List.of(
            "InputRequested",
            "InputEscalated",
            "InputAnswered",
            "InputExpired",
            "InputCancelled")) {
      assertThat(typesDelivered(type)).containsExactly(type);
    }
  }

  @Test
  void stream_withCommaSeparatedTypes_deliversEachOfThem() {
    assertThat(typesDelivered(" inputrequested , InputEscalated,,workflowStatusChanged"))
        .containsExactly(WORKFLOW_STATUS, "InputRequested", "InputEscalated");
    assertThat(typesDelivered(",")).hasSize(6);
  }

  @Test
  void stream_withUnknownType_isRejectedWithTheValidTypes() {
    final var controller = new EventsController(new ExecutionEventFeed(), tracker);

    assertThatThrownBy(() -> controller.stream(null, false, "InputRequested,Nope", null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Unknown event type: Nope")
        .hasMessageContaining(String.join(", ", EventsController.TYPES));
  }

  @Test
  void types_nameEveryKindOfEvent() {
    assertThat(EventsController.TYPES)
        .containsExactlyInAnyOrderElementsOf(
            Stream.of(ExecutionEvent.class.getPermittedSubclasses())
                .map(Class::getSimpleName)
                .toList());
  }

  private static List<ServerSentEvent<EventsController.Envelope>> resume(
      final EventsController controller, final String severity, final String lastEventId) {
    return controller.stream(null, false, null, severity, lastEventId)
        .filter(event -> event.data() != null)
        .timeout(IDLE, Flux.empty())
        .collectList()
        .block(FIRST_EVENT_DEADLINE);
  }

  @Test
  void stream_resumesAfterTheLastEventAndTellsOfGap() {
    final var feed = new ExecutionEventFeed();
    final var controller = new EventsController(feed, tracker);
    final var first =
        controller.stream(null, false, null, null, null)
            .filter(event -> event.data() != null)
            .next()
            .toFuture();
    feed.publish(workflow("r1", "RUNNING"));
    feed.publish(workflow("r2", "RUNNING"));
    final var seen = first.join();
    assertThat(seen.event()).isEqualTo(WORKFLOW_STATUS);

    final var missed = resume(controller, null, seen.id());
    assertThat(missed)
        .extracting(event -> java.util.Objects.requireNonNull(event.data()).event().executionId())
        .containsExactly("r2");

    // an id of another server run: how many were missed is not known
    final var restarted = resume(controller, "ERROR", "1-1");
    assertThat(restarted).extracting(ServerSentEvent::event).containsExactly("EventsMissed");

    for (int i = 0; i < 2500; i++) {
      feed.publish(workflow("more", "RUNNING"));
    }
    resume(controller, null, null); // returns once the feed went quiet
    final var gap = resume(controller, "ERROR", seen.id());
    assertThat(gap)
        .singleElement()
        .satisfies(event -> {
          assertThat(event.data().event())
              .isInstanceOfSatisfying(
                  ExecutionEvent.EventsMissed.class, e -> assertThat(e.count()).isEqualTo(501));
        });

    controller.destroy();
    assertThat(feed.subscriberCount()).isZero();
  }
}
