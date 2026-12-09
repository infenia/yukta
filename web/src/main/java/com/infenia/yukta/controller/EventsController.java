// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/** Live feed of what happens to all executions, for monitoring and external supervisors. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Events API", description = "Live feed of execution events")
// Jackson serializes the sealed ExecutionEvent subtypes, which AOT cannot see from Envelope.
@RegisterReflectionForBinding({
  ExecutionEvent.NodeStatusChanged.class,
  ExecutionEvent.WorkflowStatusChanged.class,
  ExecutionEvent.ControlOutcome.class,
  ExecutionEvent.LogLine.class,
  ExecutionEvent.EventsMissed.class,
  ExecutionEvent.InputRequested.class,
  ExecutionEvent.InputEscalated.class,
  ExecutionEvent.InputAnswered.class,
  ExecutionEvent.InputExpired.class,
  ExecutionEvent.InputCancelled.class,
  ExecutionEvent.AgentConversationChanged.class
})
public class EventsController implements DisposableBean {

  /** Events kept for a reader that comes back. ponytail: shared by all runs, log lines included. */
  private static final int KEPT = 2000;

  private static final int READER_BUFFER = 10_000;

  /** The kinds of event, the {@code type} of an envelope; the classes registered above. */
  public static final List<String> TYPES =
      List.of(
          "NodeStatusChanged",
          "WorkflowStatusChanged",
          "ControlOutcome",
          "LogLine",
          "EventsMissed",
          "InputRequested",
          "InputEscalated",
          "InputAnswered",
          "InputExpired",
          "InputCancelled",
          "AgentConversationChanged");

  /** Knows which runs a run started, for {@code tree}. */
  private final TaskTrackerService tracker;

  /** The newest events, with their sequence numbers, so a dropped reader can catch up. */
  private final Sinks.Many<Numbered> recent = Sinks.many().replay().limit(KEPT);

  private final AtomicLong latest = new AtomicLong();

  /** Sequence numbers start again with the server, so ids carry when it started. */
  private final String epoch = String.valueOf(System.currentTimeMillis());

  private final Disposable subscription;

  /** The version of {@link Envelope}; new fields and event kinds are additions within it. */
  public static final int VERSION = 1;

  /**
   * One event on the wire.
   *
   * @param v the version of the envelope, {@link #VERSION}
   * @param type the event kind
   * @param severity how serious it is
   * @param rootExecutionId the run at the top of the event's tree of runs (the run itself when it
   *     has no parent)
   * @param depth how many sub-workflow levels the event's run lies below the root
   * @param event the event
   */
  public record Envelope(
      int v,
      String type,
      EventSeverity severity,
      String rootExecutionId,
      int depth,
      ExecutionEvent event) {}

  private record Numbered(long seq, boolean gap, Envelope envelope) {}

  /**
   * Numbers the events from here on.
   *
   * @param feed the events of all runs
   * @param tracker tells which tree of runs an event belongs to
   */
  public EventsController(final ExecutionEventFeed feed, final TaskTrackerService tracker) {
    this.tracker = tracker;
    this.subscription =
        feed.events()
            .map(this::envelope)
            .retry() // one bad event must not end the feed of every reader
            .subscribe(envelope -> {
              final long seq = latest.get() + 1;
              recent.tryEmitNext(new Numbered(seq, false, envelope));
              latest.set(seq);
            });
  }

  @Override
  public void destroy() {
    subscription.dispose();
  }

  /** The events after the last one the reader has, or new ones only; a gap is an EventsMissed. */
  private Flux<Numbered> after(final @Nullable String lastEventId) {
    return Flux.defer(() -> {
      final long now = latest.get();
      if (lastEventId == null) {
        return since(now);
      }
      final long last = SseStreams.sequence(epoch, lastEventId);
      if (last < 0) {
        return since(now).startWith(missed(now, 0));
      }
      final long forgotten = now - KEPT;
      return last >= forgotten
          ? since(last)
          : since(forgotten).startWith(missed(forgotten, forgotten - last));
    });
  }

  private Flux<Numbered> since(final long seq) {
    return recent
        .asFlux()
        .filter(numbered -> numbered.seq() > seq)
        .onBackpressureBuffer(READER_BUFFER)
        .onErrorComplete(); // too far behind: the stream ends and the client resumes it
  }

  private static Numbered missed(final long seq, final long count) {
    final ExecutionEvent event = new ExecutionEvent.EventsMissed(count, Instant.now());
    return new Numbered(
        seq,
        true,
        new Envelope(
            VERSION, event.typeName(), EventSeverity.of(event), event.executionId(), 0, event));
  }

  private Envelope envelope(final ExecutionEvent event) {
    final TaskTrackerService.Lineage lineage = tracker.lineage(event.executionId());
    return new Envelope(
        VERSION,
        event.typeName(),
        EventSeverity.of(event),
        lineage.rootExecutionId(),
        lineage.depth(),
        event);
  }

  /**
   * Stream events of all executions as they happen.
   *
   * <p>Events are not replayed, and a slow reader misses events.
   *
   * @param executionId only events of this execution
   * @param tree with executionId, also the events of every run it started as a sub-workflow, at any
   *     depth
   * @param type only events of these kinds, a comma-separated list of {@link #TYPES} (case and
   *     blanks do not matter), such as {@code InputRequested,InputEscalated}; an unknown kind is
   *     refused with the valid ones
   * @param severity only events of this severity or above: INFO, WARN or ERROR
   * @return the events with a keep-alive comment every 15 seconds
   */
  @GetMapping(value = "/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @Operation(
      summary = "Stream execution events",
      description =
          "Live node and workflow status changes, control command outcomes, log lines and input"
              + " request changes of all executions, each with a severity (INFO, WARN, ERROR). type"
              + " takes a comma-separated list of kinds; an unknown kind is a 400 that lists the"
              + " valid ones. Each event is named after its type. Last-Event-ID resumes while the"
              + " server still keeps the events; otherwise an EventsMissed comes first.")
  @SuppressWarnings("PMD.UseObjectForClearerAPI") // one parameter per query parameter
  public Flux<ServerSentEvent<Envelope>> stream(
      @Parameter(description = "Only events of this execution") @RequestParam(required = false)
          final String executionId,
      @Parameter(
              description =
                  "With executionId, also the events of the sub-workflow runs it started, at any"
                      + " depth")
          @RequestParam(defaultValue = "false")
          final boolean tree,
      @Parameter(
              description =
                  "Only events of these kinds, comma-separated: NodeStatusChanged,"
                      + " WorkflowStatusChanged, ControlOutcome, LogLine, EventsMissed,"
                      + " InputRequested, InputEscalated, InputAnswered, InputExpired,"
                      + " InputCancelled")
          @RequestParam(required = false)
          final String type,
      @Parameter(description = "Only events of this severity or above: INFO, WARN or ERROR")
          @RequestParam(required = false)
          final String severity,
      @RequestHeader(value = "Last-Event-ID", required = false) final String lastEventId) {
    final EventSeverity minimum =
        severity == null ? EventSeverity.INFO : EventSeverity.parse(severity);
    final Set<String> kinds = kinds(type);
    return SseStreams.named(
        after(lastEventId)
            .filter(n -> {
              final Envelope envelope = n.envelope();
              final String run = envelope.event().executionId();
              final boolean ofRun =
                  executionId == null
                      || executionId.equals(run)
                      || tree && tracker.isWithin(run, executionId);
              // a gap is told to every reader, whatever it filters
              return n.gap()
                  || ofRun
                      && (kinds.isEmpty() || kinds.contains(envelope.type()))
                      && envelope.severity().compareTo(minimum) >= 0;
            })
            .map(n -> SseStreams.event(epoch + "-" + n.seq(), n.envelope().type(), n.envelope())),
        SseStreams.HEARTBEAT,
        SseStreams.DEFAULT_MAX_PER_KEY);
  }

  /**
   * Reads the {@code type} filter.
   *
   * @param type a comma-separated list of kinds, or {@code null}
   * @return the kinds as {@link #TYPES} spells them; empty for no filter
   * @throws IllegalArgumentException naming the valid kinds, for a kind that is not one
   */
  private static Set<String> kinds(final String type) {
    final Set<String> kinds = new HashSet<>();
    if (type == null) {
      return kinds;
    }
    for (final String raw : type.split(",", -1)) {
      final String name = raw.strip();
      if (!name.isEmpty()) {
        kinds.add(
            TYPES.stream()
                .filter(name::equalsIgnoreCase)
                .findFirst()
                .orElseThrow(() ->
                    new IllegalArgumentException(
                        "Unknown event type: "
                            + name
                            + ". Valid types: "
                            + String.join(", ", TYPES))));
      }
    }
    return kinds;
  }
}
