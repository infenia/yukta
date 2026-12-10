// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.model.control.OnLimit;
import com.infenia.yukta.model.workflow.PreparedWorkflow;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.RestartCommand;
import com.infenia.yukta.service.ExecutionRejectedException;
import com.infenia.yukta.service.archive.ArchivedExecution;
import com.infenia.yukta.service.archive.ExecutionArchive;
import com.infenia.yukta.service.archive.ExecutionArchiveFixture;
import com.infenia.yukta.service.control.gateway.RestartCompletionSink;
import com.infenia.yukta.service.orchestrator.WorkflowOrchestrator;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.ExecutionScheduler;
import com.infenia.yukta.service.runtime.ExecutionSchedulerFixture;
import com.infenia.yukta.service.runtime.store.ExecutionControlStore;
import com.infenia.yukta.testsupport.ErrorGuardExtension;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import java.util.Map;
import java.util.Optional;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

@NoArgsConstructor
@SuppressWarnings({
  "PMD.ExcessiveImports",
  "PMD.AvoidDuplicateLiterals",
  "PMD.TooManyStaticImports",
})
@ExpectedErrorLog({
  "ERROR com.infenia.yukta.service.control.processor.RestartCommandProcessor - ",
  "ERROR com.infenia.yukta.service.runtime.RunLauncher - "
})
class RestartCommandProcessorTest {

  private final com.infenia.yukta.service.runtime.RunLauncher launcher =
      new com.infenia.yukta.service.runtime.RunLauncher();

  /** Admission keys that never claim one. */
  private static final com.infenia.yukta.service.runtime.AdmissionKeys NO_KEYS =
      mock(com.infenia.yukta.service.runtime.AdmissionKeys.class, invocation -> Mono.empty());

  private final ExecutionControlStore registry = mock(ExecutionControlStore.class);
  private final WorkflowOrchestrator orchestrator = mock(WorkflowOrchestrator.class);
  private final RestartCompletionSink completionSink =
      mock(RestartCompletionSink.class, CALLS_REAL_METHODS);
  private ExecutionScheduler scheduler =
      ExecutionSchedulerFixture.create(0, 0, 100, OnLimit.QUEUE, java.time.Duration.ofSeconds(30));
  private final PreparedWorkflow prepared = mock(PreparedWorkflow.class);
  private final ExecutionArchive archive = ExecutionArchiveFixture.create();

  private RestartCommandProcessor processor;

  @BeforeEach
  void setUp() {
    // the new run's control is registered once it is subscribed
    when(registry.findByExecutionId(argThat((String id) -> id != null && id.startsWith("new-"))))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    processor =
        new RestartCommandProcessor(
            registry, archive, orchestrator, scheduler, NO_KEYS, completionSink, launcher);
    archive.put(new ArchivedExecution("exec-1", "s1", "w1", prepared, "v1", Map.of("k", "v")));
  }

  @Test
  void finishedExecution_isRestartedWithItsOriginalGraphAndPayload() {
    when(registry.findByExecutionId("exec-1")).thenReturn(Optional.empty());
    when(orchestrator.execute(any(), any(), any(), any(), any(), any())).thenReturn(Mono.never());

    StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1"))).verifyComplete();

    verify(orchestrator)
        .execute(eq("s1"), eq("w1"), eq("new-1"), eq(prepared), eq(Map.of("k", "v")), any());
    verify(registry, never()).remove(any());
    verify(completionSink, timeout(2000)).completeRestartSuccess("new-1");
  }

  @Test
  void runningExecution_isStoppedAndDetachedFirst() {
    final ExecutionControl control = mock(ExecutionControl.class);
    final Sinks.One<Void> safeStop = Sinks.one();
    when(control.executionId()).thenReturn("exec-1");
    when(control.safeStopSink()).thenReturn(safeStop);
    final java.util.concurrent.atomic.AtomicBoolean stopRequested =
        new java.util.concurrent.atomic.AtomicBoolean();
    when(control.stopRequested()).thenReturn(stopRequested);
    org.mockito.Mockito.doCallRealMethod().when(control).kill();
    org.mockito.Mockito.doCallRealMethod().when(control).requestStop();
    when(registry.findByExecutionId("exec-1")).thenReturn(Optional.of(control));
    when(orchestrator.execute(any(), any(), any(), any(), any(), any())).thenReturn(Mono.never());

    StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1"))).verifyComplete();

    assertThat(safeStop.asMono().toFuture()).isDone();
    assertThat(stopRequested).isTrue(); // the old run is reported as stopped, not finished
    verify(registry).remove("exec-1");
    verify(completionSink, timeout(2000)).completeRestartSuccess("new-1");
  }

  @Nested
  /* default */ final class WhenLimitsApply {

    @Test
    void finishedExecution_isRefusedWhenTheLimitsAreFull() {
      when(registry.findByExecutionId("exec-1")).thenReturn(Optional.empty());
      scheduler =
          ExecutionSchedulerFixture.create(1, 0, 0, OnLimit.REJECT, java.time.Duration.ZERO);
      scheduler.acquire("s1", "w1", 0, null);
      processor =
          new RestartCommandProcessor(
              registry, archive, orchestrator, scheduler, NO_KEYS, completionSink, launcher);

      StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1")))
          .verifyError(ExecutionRejectedException.class);

      verify(completionSink)
          .completeRestartFailure(eq("new-1"), any(ExecutionRejectedException.class));
      verify(orchestrator, never()).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void twoRestartsForTheLastSlot_onlyOneProceeds() {
      scheduler =
          ExecutionSchedulerFixture.create(1, 0, 0, OnLimit.REJECT, java.time.Duration.ZERO);
      processor =
          new RestartCommandProcessor(
              registry, archive, orchestrator, scheduler, NO_KEYS, completionSink, launcher);
      when(registry.findByExecutionId("exec-1")).thenReturn(Optional.empty());
      when(orchestrator.execute(any(), any(), any(), any(), any(), any())).thenReturn(Mono.never());

      StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1")))
          .verifyComplete();
      StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-2")))
          .verifyError(ExecutionRejectedException.class);

      verify(orchestrator).execute(any(), any(), eq("new-1"), any(), any(), any());
      verify(orchestrator, never()).execute(any(), any(), eq("new-2"), any(), any(), any());
    }

    @Test
    void runningExecution_isNotCheckedAgainstTheLimits() {
      final ExecutionControl control = mock(ExecutionControl.class);
      when(control.executionId()).thenReturn("exec-1");
      when(control.safeStopSink()).thenReturn(Sinks.one());
      when(registry.findByExecutionId("exec-1")).thenReturn(Optional.of(control));
      when(orchestrator.execute(any(), any(), any(), any(), any(), any())).thenReturn(Mono.never());

      StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1")))
          .verifyComplete();
    }

    @Test
    void runningExecution_atTheLimitWithReject_handsItsSlotToTheNewRun() {
      scheduler =
          ExecutionSchedulerFixture.create(1, 0, 0, OnLimit.REJECT, java.time.Duration.ZERO);
      scheduler.acquire("s1", "w1", 0, "exec-1"); // the live run holds the only slot
      processor =
          new RestartCommandProcessor(
              registry, archive, orchestrator, scheduler, NO_KEYS, completionSink, launcher);
      final ExecutionControl control = mock(ExecutionControl.class);
      when(control.executionId()).thenReturn("exec-1");
      when(control.safeStopSink()).thenReturn(Sinks.one());
      when(registry.findByExecutionId("exec-1")).thenReturn(Optional.of(control));
      when(orchestrator.execute(any(), any(), any(), any(), any(), any())).thenReturn(Mono.never());

      StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1")))
          .verifyComplete();

      final org.mockito.ArgumentCaptor<ExecutionScheduler.Admission> admission =
          org.mockito.ArgumentCaptor.forClass(ExecutionScheduler.Admission.class);
      verify(orchestrator, timeout(2000))
          .execute(any(), any(), eq("new-1"), any(), any(), admission.capture());
      assertThat(admission.getValue()).isNotNull();
      assertThat(admission.getValue().refused()).isFalse();
      assertThat(admission.getValue().immediate()).isTrue();
    }

    @Test
    void runningExecution_isLeftGoingWhenTheServerRefusesTheRestart() {
      scheduler =
          ExecutionSchedulerFixture.create(1, 0, 0, OnLimit.REJECT, java.time.Duration.ZERO);
      scheduler.setDraining(true);
      processor =
          new RestartCommandProcessor(
              registry, archive, orchestrator, scheduler, NO_KEYS, completionSink, launcher);
      final ExecutionControl control = mock(ExecutionControl.class);
      final Sinks.One<Void> safeStop = Sinks.one();
      when(control.safeStopSink()).thenReturn(safeStop);
      when(registry.findByExecutionId("exec-1")).thenReturn(Optional.of(control));

      StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1")))
          .verifyError(ExecutionRejectedException.class);

      assertThat(safeStop.asMono().toFuture()).isNotDone();
      verify(registry, never()).remove("exec-1");
    }

    @Test
    void orchestratorThrowingWhileBuildingTheRun_givesTheSlotBack() {
      scheduler =
          ExecutionSchedulerFixture.create(1, 0, 0, OnLimit.REJECT, java.time.Duration.ZERO);
      processor =
          new RestartCommandProcessor(
              registry, archive, orchestrator, scheduler, NO_KEYS, completionSink, launcher);
      when(registry.findByExecutionId("exec-1")).thenReturn(Optional.empty());
      when(orchestrator.execute(any(), any(), any(), any(), any(), any()))
          .thenThrow(new IllegalArgumentException("bad graph"));

      StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1")))
          .verifyError(IllegalArgumentException.class);

      assertThat(scheduler.running()).isZero();
    }
  }

  @Test
  void restartedRun_isCancelledWithTheOthersAtShutdown() {
    final java.util.concurrent.atomic.AtomicBoolean cancelled =
        new java.util.concurrent.atomic.AtomicBoolean();
    when(registry.findByExecutionId("exec-1")).thenReturn(Optional.empty());
    when(orchestrator.execute(any(), any(), any(), any(), any(), any()))
        .thenReturn(Mono.<Void>never().doOnCancel(() -> cancelled.set(true)));

    StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1"))).verifyComplete();
    org.awaitility.Awaitility.await()
        .atMost(java.time.Duration.ofSeconds(2))
        .until(() -> launcher.isLive("new-1"));
    launcher.cancelAll();

    org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(2)).untilTrue(cancelled);
    assertThat(launcher.isLive("new-1")).isFalse();
  }

  @Test
  void unknownExecution_reportsFailure_andStartsNothing() {
    StepVerifier.create(processor.process(new RestartCommand("gone", "new-2")))
        .verifyError(IllegalArgumentException.class);

    verify(completionSink).completeRestartFailure(eq("new-2"), any(IllegalArgumentException.class));
    verify(orchestrator, never()).execute(any(), any(), any(), any(), any(), any());
  }

  @Test
  void orchestratorFailingLater_isNotReportedThroughTheCompletionSink() {
    when(registry.findByExecutionId("exec-1")).thenReturn(Optional.empty());
    when(orchestrator.execute(any(), any(), any(), any(), any(), any()))
        .thenReturn(Mono.error(new RuntimeException("Orchestrator failure")));

    StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1"))).verifyComplete();

    verify(completionSink, timeout(2000)).completeRestartSuccess("new-1");
    verify(completionSink, never()).completeRestartFailure(any(), any());
  }

  @Test
  void restartingTwiceInSequence_succeedsBothTimes() {
    when(registry.findByExecutionId("exec-1")).thenReturn(Optional.empty());
    when(orchestrator.execute(any(), any(), any(), any(), any(), any())).thenReturn(Mono.never());

    StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1"))).verifyComplete();
    StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-2"))).verifyComplete();

    verify(completionSink, timeout(2000)).completeRestartSuccess("new-1");
    verify(completionSink, timeout(2000)).completeRestartSuccess("new-2");
  }

  @Test
  void restartFailingBeforeTheRunIsRegistered_isReportedAsFailure() {
    when(registry.findByExecutionId("exec-1")).thenReturn(Optional.empty());
    when(registry.findByExecutionId("new-1")).thenReturn(Optional.empty());
    when(orchestrator.execute(any(), any(), any(), any(), any(), any()))
        .thenReturn(Mono.error(new IllegalStateException("no control")));

    StepVerifier.create(processor.process(new RestartCommand("exec-1", "new-1"))).verifyComplete();

    verify(completionSink, timeout(2000))
        .completeRestartFailure(eq("new-1"), any(IllegalStateException.class));
    verify(completionSink, never()).completeRestartSuccess(any());
    ErrorGuardExtension.awaitLogged("Workflow execution failed", java.time.Duration.ofSeconds(2));
  }
}
