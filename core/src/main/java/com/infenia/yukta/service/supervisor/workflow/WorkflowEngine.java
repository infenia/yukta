// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.workflow;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.engine.Cause;
import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.Signal;
import com.infenia.yukta.plugin.util.SupervisorResultMapper;
import com.infenia.yukta.service.redact.InputRedactor;
import com.infenia.yukta.service.sessionstore.InternalSessions;
import com.infenia.yukta.service.supervisor.engine.AttachedEngine;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.support.MapAccessor;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * An engine that is a workflow of an internal session. For each event of a listed type it starts
 * the workflow with the (redacted) event and maps what the workflow ends with to commands: {@code
 * SUCCESS} with {@code {"commands": [...]}}, {@code ESCALATE} as an escalation of the request in
 * the event, {@code RETRY} once more, anything else as no opinion.
 */
@Slf4j
@SuppressWarnings({
  "PMD.CouplingBetweenObjects",
  "PMD.UseConcurrentHashMap",
  "PMD.AvoidUsingVolatile",
  "PMD.AvoidLiteralsInIfCondition",
  "PMD.AvoidSynchronizedStatement"
})
public final class WorkflowEngine implements AttachedEngine {

  /** How many event keys are remembered to drop a redelivered event. */
  private static final int SEEN_MAX = 1000;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The most commands taken from one run. */
  private static final int MAX_COMMANDS = 10;

  private final String supervisorId;

  private final WorkflowSettings settings;

  private final SupervisorWorkflowRunner runner;

  private final InternalSessions internal;

  private final InputRedactor redactor;

  /** Commands the supervisor names. */
  private final Set<String> allowed;

  /** Limits the runs of this supervisor at once. */
  private final Semaphore concurrent;

  /** Recent event keys, oldest first. */
  private final Map<String, Boolean> seen =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Boolean> eldest) {
          return size() > SEEN_MAX;
        }
      };

  /** The attachment id, which is the actor of the commands; set when the attachment starts. */
  private volatile String attachmentId;

  /**
   * Creates the supervisor.
   *
   * @param supervisorId the supervisor id (the attachment id until an attachment is set)
   * @param settings the settings
   * @param runner starts the runs
   * @param internal tells whether the session is internal
   * @param redactor masks secrets in the event
   * @param allowed the commands the supervisor names
   */
  public WorkflowEngine(
      final String supervisorId,
      final WorkflowSettings settings,
      final SupervisorWorkflowRunner runner,
      final InternalSessions internal,
      final InputRedactor redactor,
      final Set<String> allowed) {
    this.supervisorId = supervisorId;
    this.attachmentId = supervisorId;
    this.settings = settings;
    this.runner = runner;
    this.internal = internal;
    this.redactor = redactor;
    this.allowed = allowed;
    this.concurrent = new Semaphore(settings.maxConcurrent());
  }

  /**
   * Tells the supervisor under which id its attachment sends commands.
   *
   * @param id the attachment id
   */
  @Override
  public void bindTo(final String id) {
    this.attachmentId = id;
  }

  /**
   * One event at a time. A run that takes longer than its limit counts as no opinion, so it does
   * not hold up the later events, and so does one that fails.
   */
  @Override
  public Flux<Directive> run(final Flux<Signal> signals) {
    final Duration limit = settings.timeout().plusSeconds(5);
    return signals
        .ofType(Signal.Event.class)
        .concatMap(signal ->
            decide(signal.event())
                .timeout(limit, Mono.empty())
                .onErrorResume(_ -> Mono.empty())
                .flatMapIterable(commands -> directives(signal, commands)));
  }

  private static List<Directive> directives(
      final Signal.Event signal, final List<ExecutionControlCommand> commands) {
    final List<Directive> out = new ArrayList<>();
    for (final ExecutionControlCommand command : commands) {
      out.add(
          new Directive.Command(
              signal.id() + ":" + out.size(), command, Cause.event(signal.id()), null, null));
    }
    return out;
  }

  /** The commands for one event; empty for no opinion. */
  /* default */ Mono<List<ExecutionControlCommand>> decide(final ExecutionEvent event) {
    if (!settings.events().contains(event.getClass().getSimpleName())
        || !matches(event)
        || !fresh(event)) {
      return Mono.empty();
    }
    return internal
        .checkInternal(settings.sessionId())
        .filter(Boolean::booleanValue)
        .switchIfEmpty(
            Mono.fromRunnable(() ->
                log.atWarn()
                    .addKeyValue("supervisor", attachmentId)
                    .log("Session of the supervisor workflow is not internal; no opinion")))
        .filter(Boolean::booleanValue)
        .filter(_ -> concurrent.tryAcquire())
        .flatMap(_ -> attempt(event, 0).doFinally(_ -> concurrent.release()))
        .filter(commands -> !commands.isEmpty());
  }

  private Mono<List<ExecutionControlCommand>> attempt(
      final ExecutionEvent event, final int attempt) {
    return runner
        .run(
            attachmentId,
            settings.sessionId(),
            settings.workflowId(),
            payload(event),
            event.executionId(),
            settings.timeout())
        .flatMap(result ->
            "RETRY".equals(result.outcome()) && attempt == 0
                ? attempt(event, 1)
                : Mono.just(commands(event, result)));
  }

  private List<ExecutionControlCommand> commands(
      final ExecutionEvent event, final RunResult result) {
    if (!"SUCCESS".equals(result.status())) {
      return List.of();
    }
    if ("ESCALATE".equals(result.outcome())) {
      return escalation(event, result);
    }
    if (result.outcome() != null && !"SUCCESS".equals(result.outcome())) {
      return List.of();
    }
    final SupervisorResultMapper.Mapped mapped =
        SupervisorResultMapper.map(result.results(), allowed, event.executionId(), MAX_COMMANDS);
    if (mapped.dropped() > 0) {
      log.atWarn()
          .addKeyValue("supervisor", attachmentId)
          .addKeyValue("dropped", mapped.dropped())
          .log("Dropped commands the supervisor workflow may not send");
    }
    return mapped.commands();
  }

  private static List<ExecutionControlCommand> escalation(
      final ExecutionEvent event, final RunResult result) {
    final String requestId =
        switch (event) {
          case ExecutionEvent.InputRequested requested -> requested.request().id();
          case ExecutionEvent.InputEscalated escalated -> escalated.request().id();
          default -> null;
        };
    final String reason = result.reason() == null ? "escalated by a workflow" : result.reason();
    return requestId == null
        ? List.of()
        : List.of(
            new ExecutionControlCommand.EscalateInputCommand(
                event.executionId(), requestId, "workflow-escalated", reason));
  }

  private Map<String, Object> payload(final ExecutionEvent event) {
    final Map<String, Object> asMap =
        JSON.convertValue(event, new tools.jackson.core.type.TypeReference<>() {});
    final Map<String, Object> redacted = redactor.map(asMap);
    final Map<String, Object> out = new java.util.HashMap<>();
    out.put("event", redacted);
    out.put("request", redacted.get("request"));
    out.put("supervisorId", supervisorId);
    out.put("attachmentId", attachmentId);
    return out;
  }

  /** True when there is no {@code when} condition or it holds; one that cannot be read is false. */
  private boolean matches(final ExecutionEvent event) {
    final Expression when = settings.when();
    if (when == null) {
      return true;
    }
    try {
      return Boolean.TRUE.equals(
          when.getValue(
              SimpleEvaluationContext.forPropertyAccessors(new MapAccessor())
                  .withAssignmentDisabled()
                  .build(),
              payload(event).get("event"),
              Boolean.class));
    } catch (final org.springframework.expression.EvaluationException e) {
      return false;
    }
  }

  /** True the first time an event is seen: a redelivered event does not start a second run. */
  private boolean fresh(final ExecutionEvent event) {
    final String key = attachmentId + ":" + event.getClass().getSimpleName() + ":" + event;
    synchronized (seen) {
      return seen.put(key, Boolean.TRUE) == null;
    }
  }
}
