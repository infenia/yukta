// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.directive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.plugin.control.ControlActor;
import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.service.archive.ExecutionArchive;
import com.infenia.yukta.service.archive.ExecutionArchiveFixture;
import com.infenia.yukta.service.control.ControlBusService;
import com.infenia.yukta.service.log.ExecutionLogEvent;
import com.infenia.yukta.service.log.InMemoryExecutionLogStore;
import com.infenia.yukta.service.review.ControlReviewerFixture;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.store.InMemoryExecutionControlStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

@SuppressWarnings({"PMD.AvoidDuplicateLiterals", "PMD.TooManyMethods", "PMD.TooManyStaticImports"})
@NoArgsConstructor
class DirectiveDispatcherTest {

  private InMemoryExecutionControlStore registry;
  private ControlBusService controlBusService;
  private CommandHandler processor;
  private ExecutionArchive archive;

  private final InMemoryExecutionLogStore log = new InMemoryExecutionLogStore();
  private DirectiveDispatcher dispatcher;

  private ExecutionControl createControl(
      final String sessionId, final String workflowId, final String executionId) {
    return new ExecutionControl(
        sessionId,
        workflowId,
        executionId,
        null,
        Map.of(),
        Sinks.one(),
        null,
        Map.of(),
        Map.of(),
        Map.of(),
        Map.of(),
        new AtomicBoolean());
  }

  @BeforeEach
  void setUp() {
    registry = new InMemoryExecutionControlStore();
    archive = ExecutionArchiveFixture.create();
    controlBusService = mock(ControlBusService.class);
    processor = mock(CommandHandler.class);

    dispatcher =
        new DirectiveDispatcher(
            processor,
            registry,
            controlBusService,
            archive,
            log,
            ControlReviewerFixture.create(List.of()),
            new ExecutionEventFeed());
  }

  @Test
  void dispatch_commandWithActiveExecution_invokesProcessorAndAppliesDirective() {
    verifyDispatchWithActiveExecutionInvokesProcessorAndAppliesDirective();
  }

  private void verifyDispatchWithActiveExecutionInvokesProcessorAndAppliesDirective() {
    final String executionId = "exec-1";

    final ExecutionControl control = createControl("session-1", "workflow-1", executionId);
    registry.save(control);

    final ExecutionControlCommand command =
        new ExecutionControlCommand.StopNodeCommand(executionId, "node-1", false, "User requested");

    when(processor.handle(command)).thenReturn(Mono.empty());

    // When
    StepVerifier.create(dispatcher.dispatch(command)).verifyComplete();

    // Then
    verify(processor, times(1)).handle(command);
  }

  @Test
  void dispatchOrdered_killDoesNotWaitBehindAHangingEarlierCommand() {
    registry.save(createControl("session-1", "workflow-1", "exec-k"));
    final ExecutionControlCommand hangs =
        new ExecutionControlCommand.PauseWorkflowCommand("exec-k");
    final ExecutionControlCommand kill =
        new ExecutionControlCommand.StopWorkflowCommand(
            "exec-k", "now", com.infenia.yukta.plugin.control.StopMode.KILL);
    when(processor.handle(hangs)).thenReturn(Mono.never());
    when(processor.handle(kill)).thenReturn(Mono.empty());

    dispatcher.dispatchOrdered(hangs).subscribe();

    StepVerifier.create(dispatcher.dispatchOrdered(kill))
        .expectComplete()
        .verify(Duration.ofSeconds(5));
    verify(processor).handle(kill);
  }

  @Test
  void dispatch_noActiveExecution_isNotFound() {
    verifyDispatchWithNoActiveExecutionIsNotFound();
  }

  private void verifyDispatchWithNoActiveExecutionIsNotFound() {
    final ExecutionControlCommand command =
        new ExecutionControlCommand.StopNodeCommand("exec-no-exist", "node-1", false, null);

    // When
    StepVerifier.create(dispatcher.dispatch(command))
        .expectError(com.infenia.yukta.service.NotFoundException.class)
        .verify();

    // Then
    verify(processor, never()).handle(command);
  }

  @Test
  void init_registersItselfAsTheCommandExecutor() {
    dispatcher.init();

    verify(controlBusService).setCommandExecutor(any());
  }

  @Test
  void dispatchOrdered_unknownExecution_isRejectedWithReason() {
    final ExecutionControlCommand command =
        new ExecutionControlCommand.PauseWorkflowCommand("nope");

    StepVerifier.create(dispatcher.dispatchOrdered(command))
        .expectErrorMatches(e ->
            e instanceof IllegalArgumentException
                && e.getMessage().contains("Execution not found: nope"))
        .verify();
  }

  @Test
  void dispatchOrdered_recordsAppliedAndRejectedCommandsOfKnownRuns() {
    final List<com.infenia.yukta.security.AuditRecord> sunk = new ArrayList<>();
    dispatcher.setAuditSink(sunk::add);
    registry.save(createControl("s", "w", "exec-audit"));
    final ExecutionControlCommand pause =
        new ExecutionControlCommand.PauseWorkflowCommand("exec-audit");
    final ExecutionControlCommand resume =
        new ExecutionControlCommand.ResumeWorkflowCommand("exec-audit");
    when(processor.handle(pause)).thenReturn(Mono.empty());
    when(processor.handle(resume)).thenReturn(Mono.error(new IllegalStateException("not paused")));

    StepVerifier.create(dispatcher.dispatchOrdered(pause)).verifyComplete();
    StepVerifier.create(dispatcher.dispatchOrdered(resume)).expectError().verify();

    assertThat(log.readAll().collectList().block())
        .extracting(
            ExecutionLogEvent::type, ExecutionLogEvent::executionId, ExecutionLogEvent::status)
        .containsExactly(
            org.assertj.core.api.Assertions.tuple(
                ExecutionLogEvent.Type.CONTROL_APPLIED, "exec-audit", "run.pause"),
            org.assertj.core.api.Assertions.tuple(
                ExecutionLogEvent.Type.CONTROL_REJECTED, "exec-audit", "run.resume: not paused"));
    assertThat(sunk)
        .extracting(
            com.infenia.yukta.security.AuditRecord::applied,
            com.infenia.yukta.security.AuditRecord::command,
            com.infenia.yukta.security.AuditRecord::reason)
        .containsExactly(
            org.assertj.core.api.Assertions.tuple(true, "run.pause", null),
            org.assertj.core.api.Assertions.tuple(false, "run.resume", "not paused"));
  }

  @Test
  void dispatchOrdered_cancelledCommandIsRecordedAsRejected() {
    registry.save(createControl("s", "w", "exec-cancel"));
    final ExecutionControlCommand pause =
        new ExecutionControlCommand.PauseWorkflowCommand("exec-cancel");
    when(processor.handle(pause)).thenReturn(Mono.never());

    dispatcher.dispatchOrdered(pause).subscribe().dispose();

    assertThat(log.readAll().collectList().block())
        .extracting(ExecutionLogEvent::type, ExecutionLogEvent::status)
        .containsExactly(
            org.assertj.core.api.Assertions.tuple(
                ExecutionLogEvent.Type.CONTROL_REJECTED, "run.pause: cancelled"));
  }

  @Test
  void dispatchOrdered_unknownRunsAreNotRecorded() {
    StepVerifier.create(
            dispatcher.dispatchOrdered(new ExecutionControlCommand.PauseWorkflowCommand("ghost")))
        .expectError()
        .verify();

    assertThat(log.readAll().collectList().block()).isEmpty();
  }

  @Test
  void dispatchOrdered_approvedCommandOfEndedRun_isRecordedAsNotApplied() {
    StepVerifier.create(
            dispatcher
                .dispatchOrdered(new ExecutionControlCommand.PauseWorkflowCommand("ended"))
                .contextWrite(ctx ->
                    ctx.put(ControlActor.CONTEXT_KEY, "ann")
                        .put(ControlActor.APPROVED_REQUEST, new Object())))
        .expectError()
        .verify();

    assertThat(log.readAll().collectList().block())
        .singleElement()
        .satisfies(entry -> {
          assertThat(entry.type()).isEqualTo(ExecutionLogEvent.Type.CONTROL_REJECTED);
          assertThat(entry.status()).contains("run.pause", "Execution not found");
        });
  }

  @Test
  void dispatchOrdered_completesOnlyAfterTheProcessorHasApplied_andPropagatesRejections() {
    registry.save(createControl("s", "w", "exec-ack"));
    final ExecutionControlCommand command =
        new ExecutionControlCommand.PauseWorkflowCommand("exec-ack");
    final AtomicBoolean applied = new AtomicBoolean();
    when(processor.handle(command))
        .thenReturn(
            Mono.fromRunnable(() -> applied.set(true))
                .then(Mono.error(new IllegalArgumentException("not pausable"))));

    StepVerifier.create(dispatcher.dispatchOrdered(command))
        .expectErrorMatches(e -> "not pausable".equals(e.getMessage()))
        .verify();
    assertThat(applied).isTrue();
  }

  @Test
  void dispatchOrdered_appliesCommandsOfOneExecutionInSubmissionOrder() {
    registry.save(createControl("s", "w", "exec-order"));
    final ExecutionControlCommand first =
        new ExecutionControlCommand.PauseWorkflowCommand("exec-order");
    final ExecutionControlCommand second =
        new ExecutionControlCommand.ResumeWorkflowCommand("exec-order");
    final List<String> applied = new java.util.concurrent.CopyOnWriteArrayList<>();
    // the first command is slow; the second must still be applied after it
    when(processor.handle(first))
        .thenReturn(
            Mono.delay(java.time.Duration.ofMillis(150))
                .doOnNext(_ -> applied.add("pause"))
                .then(Mono.empty()));
    when(processor.handle(second))
        .thenReturn(Mono.fromRunnable(() -> applied.add("resume")).then(Mono.empty()));

    final Mono<Void> firstAck = dispatcher.dispatchOrdered(first);
    final Mono<Void> secondAck = dispatcher.dispatchOrdered(second);
    StepVerifier.create(Mono.zip(firstAck.materialize(), secondAck.materialize()).then())
        .verifyComplete();

    assertThat(applied).containsExactly("pause", "resume");
  }

  // Legacy test names for backward compatibility
  @Test
  void testDispatchStopCommand() {
    verifyDispatchWithActiveExecutionInvokesProcessorAndAppliesDirective();
  }

  @Test
  void testDispatchNoActiveExecution() {
    verifyDispatchWithNoActiveExecutionIsNotFound();
  }

  @Test
  void dispatchOrdered_restartOfFinishedArchivedExecution_reachesTheProcessor() {
    archive.put(
        new com.infenia.yukta.service.archive.ArchivedExecution(
            "finished",
            "s",
            "w",
            mock(com.infenia.yukta.model.workflow.PreparedWorkflow.class),
            "v",
            Map.of()));
    final ExecutionControlCommand restart =
        new ExecutionControlCommand.RestartCommand("finished", "new-1");
    when(processor.handle(restart)).thenReturn(Mono.empty());

    StepVerifier.create(dispatcher.dispatchOrdered(restart)).verifyComplete();

    verify(processor).handle(restart);
  }

  @Test
  void dispatchOrdered_otherCommandsForFinishedExecution_stillNeedLiveExecution() {
    archive.put(
        new com.infenia.yukta.service.archive.ArchivedExecution(
            "finished",
            "s",
            "w",
            mock(com.infenia.yukta.model.workflow.PreparedWorkflow.class),
            "v",
            Map.of()));

    StepVerifier.create(
            dispatcher.dispatchOrdered(
                new ExecutionControlCommand.PauseWorkflowCommand("finished")))
        .expectErrorMatches(e -> e.getMessage().contains("Execution not found"))
        .verify();
  }

  @Test
  void workflowOfReadsLiveOrArchivedRun() {
    registry.save(createControl("s", "live-w", "live"));
    archive.put(
        new com.infenia.yukta.service.archive.ArchivedExecution(
            "finished",
            "s",
            "archived-w",
            mock(com.infenia.yukta.model.workflow.PreparedWorkflow.class),
            "v",
            Map.of()));

    assertThat(dispatcher.workflowOf("live")).isEqualTo("live-w");
    assertThat(dispatcher.workflowOf("finished")).isEqualTo("archived-w");
    assertThat(dispatcher.workflowOf("gone")).isNull();
  }

  @Test
  void dispatchOrdered_restartOfAnUnknownExecution_isRejected() {
    StepVerifier.create(
            dispatcher.dispatchOrdered(
                new ExecutionControlCommand.RestartFromNodeCommand("gone", "n", "new")))
        .expectErrorMatches(e -> e.getMessage().contains("Execution not found: gone"))
        .verify();
  }

  @Test
  void dispatchOrdered_cancelledWaiterOfRunThatIsGone_isNotRecorded() {
    registry.save(createControl("s", "w", "exec-gone"));
    final ExecutionControlCommand running =
        new ExecutionControlCommand.PauseWorkflowCommand("exec-gone");
    final ExecutionControlCommand waiting =
        new ExecutionControlCommand.ResumeWorkflowCommand("exec-gone");
    when(processor.handle(running)).thenReturn(Mono.never());
    final var first = dispatcher.dispatchOrdered(running).subscribe();
    final var second = dispatcher.dispatchOrdered(waiting).subscribe();
    registry.remove("exec-gone");

    second.dispose();

    assertThat(log.readAll().collectList().block()).isEmpty();
    first.dispose();
  }

  @Test
  void dispatchOrdered_cancelledCommandNamesItsActor() {
    registry.save(createControl("s", "w", "exec-actor"));
    final ExecutionControlCommand pause =
        new ExecutionControlCommand.PauseWorkflowCommand("exec-actor");
    when(processor.handle(pause)).thenReturn(Mono.never());

    dispatcher
        .dispatchOrdered(pause)
        .contextWrite(reactor.util.context.Context.of(ControlActor.CONTEXT_KEY, "key:bob"))
        .subscribe()
        .dispose();

    assertThat(log.readAll().collectList().block())
        .extracting(ExecutionLogEvent::status)
        .containsExactly("run.pause [by key:bob]: cancelled");
  }
}
