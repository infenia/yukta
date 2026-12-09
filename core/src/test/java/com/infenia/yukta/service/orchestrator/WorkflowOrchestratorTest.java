// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.RemovalCause;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.model.control.OnLimit;
import com.infenia.yukta.model.workflow.PreparedWorkflow;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.model.workflow.WorkflowNode;
import com.infenia.yukta.model.workflow.WorkflowTemplate;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.store.NodeCheckpointStore;
import com.infenia.yukta.service.archive.ExecutionArchive;
import com.infenia.yukta.service.archive.ExecutionArchiveFixture;
import com.infenia.yukta.service.input.InputBroker;
import com.infenia.yukta.service.log.ExecutionLogEvent;
import com.infenia.yukta.service.log.ExecutionLogStore;
import com.infenia.yukta.service.orchestrator.assembly.NodeAssembler;
import com.infenia.yukta.service.orchestrator.compiler.WorkflowCompiler;
import com.infenia.yukta.service.orchestrator.preparator.WorkflowPreparator;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import com.infenia.yukta.service.result.ExecutionResultService;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.ExecutionScheduler;
import com.infenia.yukta.service.runtime.ExecutionSchedulerFixture;
import com.infenia.yukta.service.runtime.QueueTimeoutException;
import com.infenia.yukta.service.runtime.factory.ExecutionControlFactory;
import com.infenia.yukta.service.runtime.store.ExecutionControlStore;
import com.infenia.yukta.testing.Fixtures;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
@NoArgsConstructor
@SuppressWarnings({
  "PMD.ExcessiveImports",
  "PMD.CouplingBetweenObjects",
  "PMD.TooManyStaticImports",
  "PMD.TooManyMethods",
  "PMD.AvoidDuplicateLiterals",
  "PMD.LambdaCanBeMethodReference",
  "PMD.UseShortArrayInitializer"
})
@ExpectedErrorLog("ERROR com.infenia.yukta.service.orchestrator.WorkflowOrchestrator - ")
class WorkflowOrchestratorTest {

  @Mock private TaskTrackerService tracker;
  @Mock private ExecutionControlStore executionControlStore;
  @Mock private ExecutionControlFactory executionControlFactory;
  @Mock private NodeCheckpointStore checkpointStore;
  @Mock private WorkflowCompiler compiler;
  @Mock private WorkflowPreparator preparator;
  @Mock private ExecutionControl executionControl;

  private WorkflowOrchestrator orchestrator;

  private final ExecutionArchive executionArchive = ExecutionArchiveFixture.create();
  private final ExecutionScheduler scheduler =
      ExecutionSchedulerFixture.create(0, 0, 100, OnLimit.QUEUE, Duration.ofSeconds(30));
  private final ExecutionLogStore executionLog = org.mockito.Mockito.mock(ExecutionLogStore.class);

  @BeforeEach
  void setUp() {
    lenient().when(checkpointStore.save(anyString(), anyString(), any())).thenReturn(Mono.empty());
    lenient().when(checkpointStore.clearAsync(anyString())).thenReturn(Mono.empty());
    lenient()
        .when(checkpointStore.finishedAsync(anyString(), anyString()))
        .thenReturn(Mono.just(false));
    lenient()
        .when(tracker.finishWorkflow(anyString(), any(RunStatus.class)))
        .thenReturn(Mono.empty());
    orchestrator =
        new WorkflowOrchestrator(
            tracker,
            executionControlStore,
            executionControlFactory,
            checkpointStore,
            executionArchive,
            executionLog,
            scheduler,
            compiler,
            preparator,
            new ExecutionResultService(100, Duration.ofMinutes(5), 10));
  }

  // --- prepareWorkflow ---

  @Test
  void prepareWorkflow_delegatesToPreparator() {
    final WorkflowDefinition def = buildMinimalDefinition("wf-1");
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-a"));
    when(preparator.prepareWorkflow(def)).thenReturn(Mono.just(prepared));

    StepVerifier.create(orchestrator.prepareWorkflow(def)).expectNext(prepared).verifyComplete();

    verify(preparator).prepareWorkflow(def);
  }

  @Test
  void prepareWorkflow_propagatesPreparatorError() {
    final WorkflowDefinition def = buildMinimalDefinition("wf-err");
    when(preparator.prepareWorkflow(def))
        .thenReturn(Mono.error(new IllegalArgumentException("bad def")));

    StepVerifier.create(orchestrator.prepareWorkflow(def))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void prepareWorkflow_thatEmitsNothing_completesEmpty() {
    final WorkflowDefinition def = buildMinimalDefinition("wf-empty");
    when(preparator.prepareWorkflow(def)).thenReturn(Mono.empty());

    StepVerifier.create(orchestrator.prepareWorkflow(def)).verifyComplete();
  }

  @Test
  void execute_recordsTheDefinitionVersionOfThePreparedWorkflow() {
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-a"));
    final Map<String, Object> payload = Map.of();
    setupExecutionControl("s", "w", "exec-v", prepared, payload, Sinks.one());
    when(executionControl.prepared()).thenReturn(prepared);
    when(executionControl.payload()).thenReturn(payload);
    when(tracker.startWorkflow(eq("exec-v"), eq("s"), eq("w"), anyList())).thenReturn(Mono.empty());
    when(prepared.template().instantiate(eq("exec-v"), eq(payload))).thenReturn(Mono.empty());

    StepVerifier.create(orchestrator.execute("s", "w", "exec-v", prepared, payload))
        .verifyComplete();

    verify(tracker)
        .recordDefinitionVersion(
            "exec-v", com.infenia.yukta.service.archive.DefinitionVersion.of(prepared));
    verify(tracker).recordLineage("exec-v", null, null);
  }

  @Test
  void execute_ofSubWorkflowChild_recordsTheParentNamedInItsStartPayload() {
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-a"));
    final Map<String, Object> payload =
        Map.of(com.infenia.yukta.plugin.gateway.SubWorkflowGateway.PARENT_KEY, "exec-parent");
    setupExecutionControl("s", "w", "exec-child", prepared, payload, Sinks.one());
    when(executionControl.payload()).thenReturn(payload);
    when(tracker.startWorkflow(eq("exec-child"), eq("s"), eq("w"), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(eq("exec-child"), eq(payload))).thenReturn(Mono.empty());

    StepVerifier.create(orchestrator.execute("s", "w", "exec-child", prepared, payload))
        .verifyComplete();

    verify(tracker).recordLineage("exec-child", "exec-parent", null);
  }

  // --- execute ---

  @Test
  void execute_registersControl_startsWorkflow_andUnregistersOnCompletion() {
    final String sessionId = "sess-1";
    final String workflowId = "wf-1";
    final String executionId = "exec-1";
    final Map<String, Object> payload = Map.of("key", "val");

    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-a"));
    final Sinks.One<Void> safeStop = Sinks.one();

    setupExecutionControl(sessionId, workflowId, executionId, prepared, payload, safeStop);
    when(tracker.startWorkflow(eq(executionId), eq(sessionId), eq(workflowId), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(eq(executionId), eq(payload))).thenReturn(Mono.empty());

    StepVerifier.create(orchestrator.execute(sessionId, workflowId, executionId, prepared, payload))
        .verifyComplete();

    verify(executionControlFactory).create(sessionId, workflowId, executionId, prepared, payload);
    verify(executionControlStore).save(executionControl);
    verify(tracker).startWorkflow(executionId, sessionId, workflowId, List.of("node-a"));
    verify(executionControlStore, timeout(5000)).remove(executionId);
    verify(checkpointStore, never()).clearAsync(executionId);
  }

  @Test
  void execute_runsOnWhenTheArchiveCannotBeWritten() {
    final String sessionId = "sess-1";
    final String workflowId = "wf-1";
    final String executionId = "exec-archive-fails";
    final Map<String, Object> payload = Map.of("key", "val");
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-a"));
    final Sinks.One<Void> safeStop = Sinks.one();
    setupExecutionControl(sessionId, workflowId, executionId, prepared, payload, safeStop);
    when(tracker.startWorkflow(eq(executionId), eq(sessionId), eq(workflowId), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(eq(executionId), eq(payload))).thenReturn(Mono.empty());
    org.mockito.Mockito.doThrow(new IllegalStateException("log disk full"))
        .when(executionLog)
        .append(any());

    StepVerifier.create(orchestrator.execute(sessionId, workflowId, executionId, prepared, payload))
        .verifyComplete();

    verify(tracker).finishWorkflow(eq(executionId), any());
  }

  @Test
  @SuppressWarnings("unchecked")
  void execute_cancelsTheOpenInputRequestsWhenTheRunEnds() {
    final InputBroker broker = org.mockito.Mockito.mock(InputBroker.class);
    when(broker.cancelExecution(anyString(), anyString())).thenReturn(Mono.empty());
    final ObjectProvider<InputBroker> provider = org.mockito.Mockito.mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(broker);
    orchestrator.setInputBroker(provider);
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-a"));
    setupExecutionControl("s", "w", "exec-in", prepared, Map.of(), Sinks.one());
    when(tracker.startWorkflow(eq("exec-in"), eq("s"), eq("w"), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(eq("exec-in"), any())).thenReturn(Mono.empty());

    StepVerifier.create(orchestrator.execute("s", "w", "exec-in", prepared, Map.of()))
        .verifyComplete();

    verify(broker, timeout(5000)).cancelExecution("exec-in", "run-ended");
    verify(executionControlStore, timeout(5000)).remove("exec-in");
  }

  @Test
  @SuppressWarnings("unchecked")
  void execute_stillCleansUpWhenCancellingTheInputRequestsFails() {
    final InputBroker broker = org.mockito.Mockito.mock(InputBroker.class);
    when(broker.cancelExecution(anyString(), anyString()))
        .thenReturn(Mono.error(new IllegalStateException("store down")));
    final ObjectProvider<InputBroker> provider = org.mockito.Mockito.mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(broker);
    orchestrator.setInputBroker(provider);
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-a"));
    setupExecutionControl("s", "w", "exec-in2", prepared, Map.of(), Sinks.one());
    when(tracker.startWorkflow(eq("exec-in2"), eq("s"), eq("w"), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(eq("exec-in2"), any())).thenReturn(Mono.empty());

    StepVerifier.create(orchestrator.execute("s", "w", "exec-in2", prepared, Map.of()))
        .verifyComplete();

    verify(executionControlStore, timeout(5000)).remove("exec-in2");
  }

  @Test
  void execute_registersNothingUntilTheResultIsSubscribed() {
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-a"));

    final Mono<Void> neverSubscribed =
        orchestrator.execute("sess-1", "wf-1", "exec-1", prepared, Map.of());

    assertThat(neverSubscribed).isNotNull();
    verify(executionControlFactory, never()).create(any(), any(), any(), any(), any());
    verify(executionControlStore, never()).save(any());
    verify(tracker, never()).startWorkflow(any(), any(), any(), anyList());
  }

  @Test
  void execute_unregistersAndClearsCheckpointOnError() {
    final String sessionId = "sess-err";
    final String workflowId = "wf-err";
    final String executionId = "exec-err";
    final Map<String, Object> payload = Map.of("k", "v");

    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-x"));
    final Sinks.One<Void> safeStop = Sinks.one();

    setupExecutionControl(sessionId, workflowId, executionId, prepared, payload, safeStop);
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any()))
        .thenReturn(Mono.error(new RuntimeException("execution failed")));

    StepVerifier.create(orchestrator.execute(sessionId, workflowId, executionId, prepared, payload))
        .expectError(RuntimeException.class)
        .verify();

    verify(executionControlStore, timeout(5000)).remove(executionId);
    verify(checkpointStore, never()).clearAsync(executionId);
  }

  @Test
  void execute_runThatEndsAfterStopRequest_isReportedStoppedNotSuccess() {
    final String sessionId = "sess-drain";
    final String workflowId = "wf-drain";
    final String executionId = "exec-drain";
    final Map<String, Object> payload = Map.of();
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-d"));

    setupExecutionControl(sessionId, workflowId, executionId, prepared, payload, Sinks.one());
    when(executionControl.stopRequested()).thenReturn(new AtomicBoolean(true));
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    // the drain lets the template finish on its own, or the stop wins before it is asked
    lenient().when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.empty());

    StepVerifier.create(orchestrator.execute(sessionId, workflowId, executionId, prepared, payload))
        .verifyComplete();

    verify(tracker).finishWorkflow(executionId, RunStatus.CANCELLED);
    verify(tracker, never()).finishWorkflow(executionId, RunStatus.SUCCEEDED);
  }

  @Test
  void execute_cancelledByItsCaller_endsTheRunAsCancelled() {
    final String executionId = "exec-cancel";
    final Map<String, Object> payload = Map.of();
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-c"));

    setupExecutionControl("sess-c", "wf-c", executionId, prepared, payload, Sinks.one());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.never());

    StepVerifier.create(orchestrator.execute("sess-c", "wf-c", executionId, prepared, payload))
        .thenAwait(Duration.ofMillis(50))
        .thenCancel()
        .verify();

    // the cleanup stops the run as well; the tracker keeps the first end
    verify(tracker, atLeastOnce()).finishWorkflow(executionId, RunStatus.CANCELLED);
    verify(executionControlStore, timeout(5000)).remove(executionId);
  }

  @Test
  void execute_safeStopSinkTerminatesExecution() {
    final String sessionId = "sess-safe";
    final String workflowId = "wf-safe";
    final String executionId = "exec-safe";
    final Map<String, Object> payload = Map.of();

    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("node-q"));
    final Sinks.One<Void> safeStop = Sinks.one();

    setupExecutionControl(sessionId, workflowId, executionId, prepared, payload, safeStop);
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.never());

    final Mono<Void> execution =
        orchestrator.execute(sessionId, workflowId, executionId, prepared, payload);

    StepVerifier.create(execution).then(() -> safeStop.tryEmitEmpty()).verifyComplete();

    verify(tracker).finishWorkflow(executionId, RunStatus.CANCELLED);
    verify(tracker, never()).finishWorkflow(executionId, RunStatus.SUCCEEDED);

    verify(executionControlStore, timeout(5000)).remove(executionId);
    verify(checkpointStore, never()).clearAsync(executionId);
  }

  @Test
  void execute_tracksAllNodeIds() {
    final String sessionId = "sess-nodes";
    final String workflowId = "wf-nodes";
    final String executionId = "exec-nodes";
    final Map<String, Object> payload = Map.of("p", 1);

    final PreparedWorkflow prepared =
        buildPreparedWorkflow(List.of("trigger", "processor", "terminal"));
    final Sinks.One<Void> safeStop = Sinks.one();

    setupExecutionControl(sessionId, workflowId, executionId, prepared, payload, safeStop);
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.empty());

    StepVerifier.create(orchestrator.execute(sessionId, workflowId, executionId, prepared, payload))
        .verifyComplete();

    verify(tracker)
        .startWorkflow(
            executionId, sessionId, workflowId, List.of("trigger", "processor", "terminal"));
  }

  // --- restartFromNode ---

  @Test
  void restartFromNode_bypassesPreRestartNodes_andRunsFromRestartNode() {
    final String sessionId = "sess-restart";
    final String workflowId = "wf-restart";
    final String prevExecId = "exec-prev";
    final String newExecId = "exec-new";

    final WorkflowNode trigger = new WorkflowNode("trigger", "trigger-type", Map.of());
    final WorkflowNode processor = new WorkflowNode("processor", "proc-type", Map.of());
    final PreparedWorkflow prepared = buildPreparedWorkflowFromNodes(List.of(trigger, processor));

    final NodeAssembler[] assemblers = new NodeAssembler[] {ctx -> {}, ctx -> {}};
    when(compiler.compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(assemblers);
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(compiler.executeTemplate(
            anyString(), any(), eq(2), any(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());

    final Sinks.One<Void> safeStop = Sinks.one();
    setupRestartControl(sessionId, workflowId, newExecId, prepared, safeStop);

    StepVerifier.create(
            orchestrator.restartFromNode(
                sessionId, workflowId, prevExecId, newExecId, prepared, "processor", Map.of()))
        .verifyComplete();

    verify(compiler).compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any());
    verify(compiler)
        .executeTemplate(
            eq(newExecId), any(), eq(2), any(), eq(sessionId), eq(workflowId), anyList());
    verify(executionControlStore, timeout(5000)).remove(newExecId);
    verify(checkpointStore, never()).clearAsync(newExecId);
    verify(tracker).recordLineage(newExecId, null, prevExecId);
  }

  @Test
  void restartFromNode_withCheckpointForParent_recordsTheReplayedOutputAsFinished() {
    final String sessionId = "sess-checkpoint";
    final String workflowId = "wf-checkpoint";
    final String prevExecId = "exec-cp-prev";
    final String newExecId = "exec-cp-new";
    final String restartNodeId = "processor";

    final WorkflowNode trigger = new WorkflowNode("trigger", "trigger-type", Map.of());
    final WorkflowNode processor = new WorkflowNode("processor", "proc-type", Map.of());
    final PreparedWorkflow prepared = buildPreparedWorkflowFromNodes(List.of(trigger, processor));

    final NodeAssembler[] assemblers = new NodeAssembler[] {ctx -> {}, ctx -> {}};
    when(compiler.compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(assemblers);
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(compiler.executeTemplate(
            anyString(), any(), eq(2), any(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());

    final Sinks.One<Void> safeStop = Sinks.one();
    setupRestartControl(sessionId, workflowId, newExecId, prepared, safeStop);

    @SuppressWarnings("unchecked")
    final Message<String> checkpoint =
        (Message<String>) org.mockito.Mockito.mock(com.infenia.yukta.message.DefaultMessage.class);
    when(checkpointStore.markComplete(newExecId, "trigger")).thenReturn(Mono.empty());

    StepVerifier.create(
            orchestrator.restartFromNode(
                sessionId,
                workflowId,
                prevExecId,
                newExecId,
                prepared,
                restartNodeId,
                Map.of("trigger", List.of(checkpoint))))
        .verifyComplete();

    verify(compiler).compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any());
    // the replayed output is recorded as finished, so resuming this run does not repeat the node
    verify(checkpointStore).markComplete(newExecId, "trigger");
  }

  @Test
  void restartFromNode_unregistersAndClearsCheckpointOnError() {
    final String sessionId = "sess-restart-err";
    final String workflowId = "wf-restart-err";
    final String prevExecId = "exec-r-prev";
    final String newExecId = "exec-r-new";

    final WorkflowNode node = new WorkflowNode("trigger", "trigger-type", Map.of());
    final PreparedWorkflow prepared = buildPreparedWorkflowFromNodes(List.of(node));

    final NodeAssembler[] assemblers = new NodeAssembler[] {ctx -> {}};
    when(compiler.compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(assemblers);
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(compiler.executeTemplate(
            anyString(), any(), eq(1), any(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.error(new RuntimeException("restart execution failed")));

    final Sinks.One<Void> safeStop = Sinks.one();
    setupRestartControl(sessionId, workflowId, newExecId, prepared, safeStop);

    StepVerifier.create(
            orchestrator.restartFromNode(
                sessionId, workflowId, prevExecId, newExecId, prepared, "trigger", Map.of()))
        .expectError(RuntimeException.class)
        .verify();

    verify(executionControlStore, timeout(5000)).remove(newExecId);
    verify(checkpointStore, never()).clearAsync(newExecId);
  }

  @Test
  void restartFromNode_unknownNode_errorsWithoutRegisteringExecution() {
    final WorkflowNode node = new WorkflowNode("trigger", "t", Map.of());
    final PreparedWorkflow prepared = buildPreparedWorkflowFromNodes(List.of(node));

    final Mono<Void> restart =
        orchestrator.restartFromNode("s", "w", "prev", "new", prepared, "ghost", Map.of());

    StepVerifier.create(restart)
        .expectErrorMatches(e ->
            e instanceof IllegalArgumentException
                && e.getMessage().contains("Unknown restart node: ghost"))
        .verify();
    verify(executionControlStore, never()).save(any());
  }

  @Test
  void restartFromNode_safeStopSinkTerminatesExecution() {
    final String sessionId = "sess-rs-stop";
    final String workflowId = "wf-rs-stop";
    final String prevExecId = "exec-rs-prev";
    final String newExecId = "exec-rs-new";

    final WorkflowNode node = new WorkflowNode("trigger", "t", Map.of());
    final PreparedWorkflow prepared = buildPreparedWorkflowFromNodes(List.of(node));

    final NodeAssembler[] assemblers = new NodeAssembler[] {ctx -> {}};
    when(compiler.compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(assemblers);
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    // deferred: the safe stop may end the run before the template is ever subscribed
    lenient()
        .when(
            compiler.executeTemplate(
                anyString(), any(), eq(1), any(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.never());

    final Sinks.One<Void> safeStop = Sinks.one();
    setupRestartControl(sessionId, workflowId, newExecId, prepared, safeStop);

    final Mono<Void> restart =
        orchestrator.restartFromNode(
            sessionId, workflowId, prevExecId, newExecId, prepared, "trigger", Map.of());

    StepVerifier.create(restart).then(() -> safeStop.tryEmitEmpty()).verifyComplete();

    verify(tracker).finishWorkflow(newExecId, RunStatus.CANCELLED);
    verify(tracker, never()).finishWorkflow(newExecId, RunStatus.SUCCEEDED);

    verify(executionControlStore, timeout(5000)).remove(newExecId);
    verify(checkpointStore, never()).clearAsync(newExecId);
  }

  @Test
  void restartFromNode_withNoCheckpointForParent_replacesPreRestartAssemblerWithEmpty() {
    final String sessionId = "sess-no-cp";
    final String workflowId = "wf-no-cp";
    final String prevExecId = "exec-no-cp-prev";
    final String newExecId = "exec-no-cp-new";

    final WorkflowNode trigger = new WorkflowNode("trigger", "t", Map.of());
    final WorkflowNode processor = new WorkflowNode("processor", "p", Map.of());
    final WorkflowNode terminal = new WorkflowNode("terminal", "term", Map.of());
    final PreparedWorkflow prepared =
        buildPreparedWorkflowFromNodes(List.of(trigger, processor, terminal));

    final NodeAssembler[] assemblers = new NodeAssembler[] {ctx -> {}, ctx -> {}, ctx -> {}};
    when(compiler.compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(assemblers);
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(compiler.executeTemplate(
            anyString(), any(), eq(3), any(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());

    final Sinks.One<Void> safeStop = Sinks.one();
    setupRestartControl(sessionId, workflowId, newExecId, prepared, safeStop);

    // restartNodeId = "terminal" (index 2) → trigger (0) and processor (1) get bypassed
    // No checkpoints provided → both become Flux.empty assemblers
    StepVerifier.create(
            orchestrator.restartFromNode(
                sessionId, workflowId, prevExecId, newExecId, prepared, "terminal", Map.of()))
        .verifyComplete();

    verify(compiler).compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any());
    verify(compiler)
        .executeTemplate(
            eq(newExecId), any(), eq(3), any(), eq(sessionId), eq(workflowId), anyList());
  }

  @Test
  void restartFromNode_rerunsOnlyDescendants_replaysBoundary_andLeavesIndependentBranchesSilent() {
    final WorkflowNode source = new WorkflowNode("t1", "trigger-type", Map.of());
    final WorkflowNode worker = new WorkflowNode("p", "proc-type", Map.of());
    final WorkflowNode independent = new WorkflowNode("t2", "trigger-type", Map.of());
    final WorkflowTemplate template = org.mockito.Mockito.mock(WorkflowTemplate.class);
    final PreparedWorkflow prepared =
        new PreparedWorkflow(
            List.of(),
            Map.of("t1", List.of(worker), "p", List.of(), "t2", List.of()),
            Map.of("t1", List.of(), "p", List.of(source), "t2", List.of()),
            Map.of(),
            List.of(source, worker, independent),
            template);

    final NodeAssembler kept = ctx -> {};
    final NodeAssembler[] assemblers = new NodeAssembler[] {ctx -> {}, kept, ctx -> {}};
    when(compiler.compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(assemblers);
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(compiler.executeTemplate(
            anyString(), any(), eq(3), any(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    setupRestartControl("s", "w", "new", prepared, Sinks.one());
    final Message<?> recorded =
        org.mockito.Mockito.mock(com.infenia.yukta.message.DefaultMessage.class);
    executionArchive.put(
        new com.infenia.yukta.service.archive.ArchivedExecution(
            "old", "s", "w", prepared, "v", Map.of("k", "v")));

    StepVerifier.create(
            orchestrator.restartFromNode(
                "s", "w", "old", "new", prepared, "p", Map.of("t1", List.of(recorded))))
        .verifyComplete();

    assertThat(assemblers[1]).isSameAs(kept);
    // the replayed input is recorded under the new execution so it can be restarted in turn
    verify(checkpointStore).save("new", "t1", recorded);
    assertThat(executionArchive.find("new")).isPresent();
    // the original start payload is kept, so a later resume or restart still has it
    assertThat(executionArchive.find("new").orElseThrow().payload()).containsEntry("k", "v");
  }

  /** Builds t1 -> p, plus t2 and t3 on their own; a restart from p leaves t2 and t3 silent. */
  private PreparedWorkflow withTwoIndependentTriggers() {
    final WorkflowNode source = new WorkflowNode("t1", "trigger-type", Map.of());
    final WorkflowNode worker = new WorkflowNode("p", "proc-type", Map.of());
    final PreparedWorkflow prepared =
        new PreparedWorkflow(
            List.of(),
            Map.of("t1", List.of(worker), "p", List.of(), "t2", List.of(), "t3", List.of()),
            Map.of("t1", List.of(), "p", List.of(source), "t2", List.of(), "t3", List.of()),
            Map.of(),
            List.of(
                source,
                worker,
                new WorkflowNode("t2", "trigger-type", Map.of()),
                new WorkflowNode("t3", "trigger-type", Map.of())),
            org.mockito.Mockito.mock(WorkflowTemplate.class));
    when(compiler.compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(new NodeAssembler[] {ctx -> {}, ctx -> {}, ctx -> {}, ctx -> {}});
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(compiler.executeTemplate(
            anyString(), any(), eq(4), any(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    setupRestartControl("s", "w", "new", prepared, Sinks.one());
    return prepared;
  }

  @Test
  void rerun_carriesTheOutputOfFinishedSilentNodes_soResumingTheNewRunSkipsThem() {
    final PreparedWorkflow prepared = withTwoIndependentTriggers();
    final Message<?> recorded =
        org.mockito.Mockito.mock(com.infenia.yukta.message.DefaultMessage.class);
    when(checkpointStore.finishedAsync("old", "t2")).thenReturn(Mono.just(true));
    when(checkpointStore.getAll("old", "t2"))
        .thenReturn(reactor.core.publisher.Flux.just(recorded));
    when(checkpointStore.saveAll("new", "t2", List.of(recorded))).thenReturn(Mono.empty());
    when(checkpointStore.markComplete("new", "t2")).thenReturn(Mono.empty());
    // t3 finished too, but its output can no longer be read: the run goes on without it
    when(checkpointStore.finishedAsync("old", "t3")).thenReturn(Mono.just(true));
    when(checkpointStore.getAll("old", "t3"))
        .thenReturn(reactor.core.publisher.Flux.error(new IllegalStateException("gone")));

    StepVerifier.create(
            orchestrator.restartFromNode("s", "w", "old", "new", prepared, "p", Map.of()))
        .verifyComplete();

    verify(checkpointStore).saveAll("new", "t2", List.of(recorded));
    verify(checkpointStore).markComplete("new", "t2");
    verify(checkpointStore, never()).markComplete("new", "t3");
    // a node that runs again is not copied
    verify(checkpointStore, never()).finishedAsync("old", "p");
  }

  @Test
  void execute_archivesTheRun_andKeepsItsRecordedOutputsAfterItEnds() {
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    setupExecutionControl("s", "w", "e1", prepared, Map.of("k", "v"), Sinks.one());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.empty());

    StepVerifier.create(orchestrator.execute("s", "w", "e1", prepared, Map.of("k", "v")))
        .verifyComplete();

    final var archived = executionArchive.find("e1").orElseThrow();
    assertThat(archived.prepared()).isSameAs(prepared);
    assertThat(archived.payload()).containsEntry("k", "v");
    assertThat(archived.definitionVersion()).hasSize(16);
    final org.mockito.ArgumentCaptor<ExecutionLogEvent> logged =
        org.mockito.ArgumentCaptor.forClass(ExecutionLogEvent.class);
    verify(executionLog).append(logged.capture());
    assertThat(logged.getValue().type()).isEqualTo(ExecutionLogEvent.Type.RUN_STARTED);
    assertThat(logged.getValue().executionId()).isEqualTo("e1");
    assertThat(logged.getValue().definitionVersion()).isEqualTo(archived.definitionVersion());
    verify(checkpointStore, never()).clearAsync("e1");
  }

  @Test
  void execute_freesTheOutputsOfExecutionsThatFallOutOfTheArchive() {
    final ExecutionArchive smallArchive = new ExecutionArchive(1);
    final WorkflowOrchestrator small =
        new WorkflowOrchestrator(
            tracker,
            executionControlStore,
            executionControlFactory,
            checkpointStore,
            smallArchive,
            executionLog,
            scheduler,
            compiler,
            preparator,
            new ExecutionResultService(100, Duration.ofMinutes(5), 10));
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    lenient()
        .when(executionControlFactory.create(anyString(), anyString(), anyString(), any(), any()))
        .thenReturn(executionControl);
    lenient().when(executionControl.safeStopSink()).thenAnswer(inv -> Sinks.one());
    lenient().when(executionControl.stopRequested()).thenAnswer(inv -> new AtomicBoolean());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.empty());

    StepVerifier.create(small.execute("s", "w", "e1", prepared, Map.of())).verifyComplete();
    StepVerifier.create(small.execute("s", "w", "e2", prepared, Map.of())).verifyComplete();

    verify(checkpointStore).clearAsync("e1");
    verify(checkpointStore, never()).clearAsync("e2");
  }

  @Test
  void execute_waitsInQueueWhenTheLimitIsReached_andReportsQueuedThenRunning() {
    final ExecutionScheduler limited =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, Duration.ofSeconds(30));
    final WorkflowOrchestrator queued =
        new WorkflowOrchestrator(
            tracker,
            executionControlStore,
            executionControlFactory,
            checkpointStore,
            executionArchive,
            executionLog,
            limited,
            compiler,
            preparator,
            new ExecutionResultService(100, Duration.ofMinutes(5), 10));
    final ExecutionScheduler.Permit holder = limited.acquire("s", "w", 0, null).permit().block();
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    lenient()
        .when(executionControlFactory.create(anyString(), anyString(), anyString(), any(), any()))
        .thenReturn(executionControl);
    lenient().when(executionControl.safeStopSink()).thenAnswer(inv -> Sinks.one());
    lenient().when(executionControl.stopRequested()).thenAnswer(inv -> new AtomicBoolean());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.empty());

    StepVerifier.create(queued.execute("s", "w", "e-queued", prepared, Map.of()))
        .expectSubscription()
        .then(() -> {
          verify(tracker).emitWorkflowStatusEvent("e-queued", RunStatus.QUEUED);
          verify(tracker, never()).emitWorkflowStatusEvent("e-queued", RunStatus.RUNNING);
          holder.release();
        })
        .verifyComplete();

    verify(tracker).emitWorkflowStatusEvent("e-queued", RunStatus.RUNNING);
    assertThat(limited.running()).isZero();
  }

  @Test
  void execute_reportsRunningWithoutQueuedWhenSlotIsFree() {
    final ExecutionScheduler open =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, Duration.ofSeconds(30));
    final WorkflowOrchestrator immediate =
        new WorkflowOrchestrator(
            tracker,
            executionControlStore,
            executionControlFactory,
            checkpointStore,
            executionArchive,
            executionLog,
            open,
            compiler,
            preparator,
            new ExecutionResultService(100, Duration.ofMinutes(5), 10));
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    lenient()
        .when(executionControlFactory.create(anyString(), anyString(), anyString(), any(), any()))
        .thenReturn(executionControl);
    lenient().when(executionControl.safeStopSink()).thenAnswer(inv -> Sinks.one());
    lenient().when(executionControl.stopRequested()).thenAnswer(inv -> new AtomicBoolean());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.empty());

    StepVerifier.create(immediate.execute("s", "w", "e-free", prepared, Map.of())).verifyComplete();

    verify(tracker).emitWorkflowStatusEvent("e-free", RunStatus.RUNNING);
    verify(tracker, never()).emitWorkflowStatusEvent("e-free", RunStatus.QUEUED);
  }

  @Test
  void execute_endsTimedOutWhenItWaitedTooLongInTheQueue() {
    final ExecutionScheduler limited =
        ExecutionSchedulerFixture.create(
            1, 0, 10, OnLimit.QUEUE, Duration.ofSeconds(30), Duration.ofMillis(50));
    final WorkflowOrchestrator queued =
        new WorkflowOrchestrator(
            tracker,
            executionControlStore,
            executionControlFactory,
            checkpointStore,
            executionArchive,
            executionLog,
            limited,
            compiler,
            preparator,
            new ExecutionResultService(100, Duration.ofMinutes(5), 10));
    limited.acquire("s", "w", 0, null).permit().block();
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    lenient()
        .when(executionControlFactory.create(anyString(), anyString(), anyString(), any(), any()))
        .thenReturn(executionControl);
    lenient().when(executionControl.safeStopSink()).thenAnswer(inv -> Sinks.one());
    lenient().when(executionControl.stopRequested()).thenAnswer(inv -> new AtomicBoolean());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(tracker.finishWorkflow(anyString(), any())).thenReturn(Mono.empty());

    StepVerifier.create(queued.execute("s", "w", "e-late", prepared, Map.of()))
        .expectError(QueueTimeoutException.class)
        .verify(Duration.ofSeconds(5));

    verify(tracker).finishWorkflow("e-late", RunStatus.TIMED_OUT);
  }

  @Test
  void execute_releasesItsSlotWhenTheBodyFails() {
    final ExecutionScheduler limited =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, Duration.ofSeconds(30));
    final WorkflowOrchestrator single =
        new WorkflowOrchestrator(
            tracker,
            executionControlStore,
            executionControlFactory,
            checkpointStore,
            executionArchive,
            executionLog,
            limited,
            compiler,
            preparator,
            new ExecutionResultService(100, Duration.ofMinutes(5), 10));
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    setupExecutionControl("s", "w", "e-fail", prepared, Map.of(), Sinks.one());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any()))
        .thenReturn(Mono.error(new IllegalStateException("boom")));

    StepVerifier.create(single.execute("s", "w", "e-fail", prepared, Map.of()))
        .expectError(IllegalStateException.class)
        .verify();

    assertThat(limited.running()).isZero();
  }

  // --- helpers ---

  private WorkflowDefinition buildMinimalDefinition(final String workflowId) {
    final var node = Fixtures.node("node-a", "trigger-type", Map.of());
    final var edge = new WorkflowDefinition.Edge("node-a", "node-a", "default");
    return Fixtures.workflow(workflowId, "Test workflow", List.of(node), List.of(edge));
  }

  @Test
  void execute_keepsCheckpointsOfEvictedRunningRunUntilItEnds() {
    final WorkflowOrchestrator small =
        new WorkflowOrchestrator(
            tracker,
            executionControlStore,
            executionControlFactory,
            checkpointStore,
            new ExecutionArchive(1),
            executionLog,
            scheduler,
            compiler,
            preparator,
            new ExecutionResultService(100, Duration.ofMinutes(5), 10));
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    lenient()
        .when(executionControlFactory.create(anyString(), anyString(), anyString(), any(), any()))
        .thenReturn(executionControl);
    lenient().when(executionControl.safeStopSink()).thenAnswer(inv -> Sinks.one());
    lenient().when(executionControl.stopRequested()).thenAnswer(inv -> new AtomicBoolean());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    final Sinks.Empty<Void> e1Body = Sinks.empty();
    when(prepared.template().instantiate(eq("e1"), any())).thenReturn(e1Body.asMono());
    when(prepared.template().instantiate(eq("e2"), any())).thenReturn(Mono.empty());
    when(executionControlStore.findByExecutionId("e1"))
        .thenReturn(java.util.Optional.of(executionControl));

    small.execute("s", "w", "e1", prepared, Map.of()).subscribe();
    // e1 starts on another thread: e2 must register after it, or e1 is never evicted
    org.awaitility.Awaitility.await().until(() -> e1Body.currentSubscriberCount() > 0);
    StepVerifier.create(small.execute("s", "w", "e2", prepared, Map.of())).verifyComplete();

    // e1 fell out of the archive while still running: its checkpoints must stay.
    verify(checkpointStore, never()).clearAsync("e1");

    e1Body.tryEmitEmpty();

    // The body runs on boundedElastic, so the clear lands asynchronously.
    verify(checkpointStore, timeout(5000)).clearAsync("e1");
  }

  @Test
  void execute_clearsCheckpointsOfFinishedRunOnEviction() {
    final WorkflowOrchestrator small =
        new WorkflowOrchestrator(
            tracker,
            executionControlStore,
            executionControlFactory,
            checkpointStore,
            new ExecutionArchive(1),
            executionLog,
            scheduler,
            compiler,
            preparator,
            new ExecutionResultService(100, Duration.ofMinutes(5), 10));
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    lenient()
        .when(executionControlFactory.create(anyString(), anyString(), anyString(), any(), any()))
        .thenReturn(executionControl);
    lenient().when(executionControl.safeStopSink()).thenAnswer(inv -> Sinks.one());
    lenient().when(executionControl.stopRequested()).thenAnswer(inv -> new AtomicBoolean());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.empty());

    StepVerifier.create(small.execute("s", "w", "old", prepared, Map.of())).verifyComplete();
    StepVerifier.create(small.execute("s", "w", "new", prepared, Map.of())).verifyComplete();

    verify(checkpointStore).clearAsync("old");
  }

  private PreparedWorkflow reservedSetUp() {
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    lenient()
        .when(executionControlFactory.create(anyString(), anyString(), anyString(), any(), any()))
        .thenReturn(executionControl);
    lenient().when(executionControl.safeStopSink()).thenAnswer(inv -> Sinks.one());
    lenient().when(executionControl.stopRequested()).thenAnswer(inv -> new AtomicBoolean());
    lenient()
        .when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    lenient().when(prepared.template().instantiate(anyString(), any())).thenReturn(Mono.empty());
    return prepared;
  }

  private WorkflowOrchestrator orchestratorWith(final ExecutionScheduler limited) {
    return new WorkflowOrchestrator(
        tracker,
        executionControlStore,
        executionControlFactory,
        checkpointStore,
        executionArchive,
        executionLog,
        limited,
        compiler,
        preparator,
        new ExecutionResultService(100, Duration.ofMinutes(5), 10));
  }

  @Test
  void execute_reservedSlot_isUsedAndReleased() {
    final ExecutionScheduler limited =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, Duration.ofSeconds(30));
    final PreparedWorkflow prepared = reservedSetUp();
    final ExecutionScheduler.Admission admission = limited.acquire("s", "w", 0, "e-res");
    assertThat(limited.running()).isEqualTo(1);

    StepVerifier.create(
            orchestratorWith(limited).execute("s", "w", "e-res", prepared, Map.of(), admission))
        .verifyComplete();

    assertThat(limited.running()).isZero();
  }

  @Test
  void execute_reservedQueuedSlot_waitsAndShowsQueued() {
    final ExecutionScheduler limited =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, Duration.ofSeconds(30));
    final PreparedWorkflow prepared = reservedSetUp();
    final ExecutionScheduler.Permit held = limited.acquire("s", "w", 0, null).permit().block();
    final ExecutionScheduler.Admission admission = limited.acquire("s", "w", 0, "e-wait");
    assertThat(admission.immediate()).isFalse();

    final var done =
        orchestratorWith(limited)
            .execute("s", "w", "e-wait", prepared, Map.of(), admission)
            .toFuture();
    assertThat(done.isDone()).isFalse();
    held.release();

    // The run itself moves to another thread once the slot is granted.
    done.orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();
    verify(tracker).emitWorkflowStatusEvent("e-wait", RunStatus.QUEUED);
    assertThat(limited.running()).isZero();
  }

  @Test
  void execute_queuedRun_isLoggedWithItsPayloadBeforeItGetsSlot() {
    // the start is in the log while the run waits, so a restart marks it ABORTED and a resume
    // starts it again: a queued start survives a restart without a queue of its own
    final ExecutionScheduler limited =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, Duration.ofSeconds(30));
    final PreparedWorkflow prepared = reservedSetUp();
    final ExecutionScheduler.Permit held = limited.acquire("s", "w", 0, null).permit().block();
    final ExecutionScheduler.Admission admission = limited.acquire("s", "w", 0, "e-q");

    final reactor.core.Disposable run =
        orchestratorWith(limited)
            .execute("s", "w", "e-q", prepared, Map.of("k", "v"), admission)
            .subscribe();

    final org.mockito.ArgumentCaptor<ExecutionLogEvent> logged =
        org.mockito.ArgumentCaptor.forClass(ExecutionLogEvent.class);
    verify(executionLog, timeout(5000)).append(logged.capture());
    assertThat(logged.getValue().type()).isEqualTo(ExecutionLogEvent.Type.RUN_STARTED);
    assertThat(logged.getValue().payload()).containsEntry("k", "v");
    assertThat(limited.queued()).isEqualTo(1);
    run.dispose();
    held.release();
  }

  @Test
  void execute_startsTrackingOnTheCallersThread_soStartedRunCanBeRead() {
    final ExecutionScheduler limited =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, Duration.ofSeconds(30));
    final PreparedWorkflow prepared = reservedSetUp();
    final ExecutionScheduler.Admission admission = limited.acquire("s", "w", 0, "e-read");

    orchestratorWith(limited)
        .execute("s", "w", "e-read", prepared, Map.of(), admission)
        .toFuture()
        .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS);

    // No waiting: the run is tracked by the time subscribe returns.
    verify(tracker).startWorkflow(eq("e-read"), eq("s"), eq("w"), anyList());
  }

  @Test
  void execute_whenTrackingCannotStart_givesTheReservedSlotBack() {
    final ExecutionScheduler limited =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, Duration.ofSeconds(30));
    final PreparedWorkflow prepared = reservedSetUp();
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.error(new IllegalStateException("no tracker")));
    final ExecutionScheduler.Admission admission = limited.acquire("s", "w", 0, "e-bad");

    StepVerifier.create(
            orchestratorWith(limited).execute("s", "w", "e-bad", prepared, Map.of(), admission))
        .expectError(IllegalStateException.class)
        .verify();
    // Without a reserved slot there is nothing to give back.
    StepVerifier.create(orchestratorWith(limited).execute("s", "w", "e-bad2", prepared, Map.of()))
        .expectError(IllegalStateException.class)
        .verify();

    assertThat(limited.running()).isZero();
  }

  @Test
  void execute_endsTimedOutWhenTheSessionExecutionTimeoutFires() {
    final PreparedWorkflow prepared = buildPreparedWorkflow(List.of("n1"));
    setupExecutionControl("s", "w", "e-slow", prepared, Map.of(), Sinks.one());
    when(tracker.startWorkflow(anyString(), anyString(), anyString(), anyList()))
        .thenReturn(Mono.empty());
    when(prepared.template().instantiate(eq("e-slow"), any()))
        .thenReturn(
            Mono.error(
                new com.infenia.yukta.service.orchestrator.compiler.ExecutionTimeoutException(5)));

    StepVerifier.create(orchestrator.execute("s", "w", "e-slow", prepared, Map.of()))
        .expectError(java.util.concurrent.TimeoutException.class)
        .verify();

    verify(tracker).finishWorkflow("e-slow", RunStatus.TIMED_OUT);
  }

  private PreparedWorkflow buildPreparedWorkflow(final List<String> nodeIds) {
    final List<WorkflowNode> nodes =
        nodeIds.stream().map(id -> new WorkflowNode(id, "type", Map.of())).toList();
    return buildPreparedWorkflowFromNodes(nodes);
  }

  private PreparedWorkflow buildPreparedWorkflowFromNodes(final List<WorkflowNode> nodes) {
    final WorkflowTemplate template = org.mockito.Mockito.mock(WorkflowTemplate.class);
    // The nodes form a chain: each one feeds the next.
    final Map<String, List<WorkflowNode>> children = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<String, List<WorkflowNode>> parents = new java.util.concurrent.ConcurrentHashMap<>();
    nodes.forEach(n -> {
      children.put(n.nodeId(), List.of());
      parents.put(n.nodeId(), List.of());
    });
    for (int i = 0; i + 1 < nodes.size(); i++) {
      children.put(nodes.get(i).nodeId(), List.of(nodes.get(i + 1)));
      parents.put(nodes.get(i + 1).nodeId(), List.of(nodes.get(i)));
    }
    return new PreparedWorkflow(List.of(), children, parents, Map.of(), nodes, template);
  }

  private void setupExecutionControl(
      final String sessionId,
      final String workflowId,
      final String executionId,
      final PreparedWorkflow prepared,
      final Map<String, Object> payload,
      final Sinks.One<Void> safeStop) {
    when(executionControlFactory.create(sessionId, workflowId, executionId, prepared, payload))
        .thenReturn(executionControl);
    doNothing().when(executionControlStore).save(executionControl);
    doNothing().when(executionControlStore).remove(executionId);
    when(executionControl.safeStopSink()).thenReturn(safeStop);
    lenient().when(executionControl.stopRequested()).thenReturn(new AtomicBoolean());
  }

  @Test
  void restart_thatCannotBeginGivesBackItsSlotEvenWhenThatSlotHasFailed() {
    final PreparedWorkflow prepared =
        buildPreparedWorkflowFromNodes(
            List.of(new WorkflowNode("trigger", "trigger-type", Map.of())));
    final ExecutionScheduler.Admission failedSlot =
        new ExecutionScheduler.Admission(
            false, Mono.error(new IllegalStateException("slot gone")), false);

    StepVerifier.create(
            orchestrator.restartFromNode(
                "s", "w", "prev", "new", prepared, "no-such-node", Map.of(), failedSlot))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void pendingCleanupOfAnEvictedRunClearsItsCheckpoints() {
    orchestrator.onPendingRemoved("evicted-while-running", RemovalCause.SIZE);

    verify(checkpointStore).clearAsync("evicted-while-running");
  }

  @Test
  void pendingCleanupThatWasNotAnEvictionLeavesCheckpointsAlone() {
    orchestrator.onPendingRemoved("cleaned-up", RemovalCause.EXPLICIT);

    verify(checkpointStore, never()).clearAsync("cleaned-up");
  }

  @Test
  void pendingCleanupWhoseCheckpointsCannotBeClearedDoesNotFail() {
    when(checkpointStore.clearAsync("evicted"))
        .thenReturn(Mono.error(new IllegalStateException("database down")));

    orchestrator.onPendingRemoved("evicted", RemovalCause.SIZE);

    verify(checkpointStore).clearAsync("evicted");
  }

  private void setupRestartControl(
      final String sessionId,
      final String workflowId,
      final String executionId,
      final PreparedWorkflow prepared,
      final Sinks.One<Void> safeStop) {
    when(executionControlFactory.create(
            eq(sessionId), eq(workflowId), eq(executionId), eq(prepared), any()))
        .thenReturn(executionControl);
    doNothing().when(executionControlStore).save(executionControl);
    doNothing().when(executionControlStore).remove(executionId);
    when(executionControl.safeStopSink()).thenReturn(safeStop);
    lenient().when(executionControl.stopRequested()).thenReturn(new AtomicBoolean());
  }

  @Test
  void restartFromNode_graphThatCannotBeCompiled_givesTheReservedSlotBack() {
    final WorkflowNode trigger = new WorkflowNode("trigger", "trigger-type", Map.of());
    final PreparedWorkflow prepared = buildPreparedWorkflowFromNodes(List.of(trigger));
    when(compiler.compileRerunAssemblers(any(), any(), any(), any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("cannot compile"));
    final ExecutionScheduler limited =
        ExecutionSchedulerFixture.create(1, 0, 0, OnLimit.REJECT, Duration.ZERO);
    final ExecutionScheduler.Admission admission = limited.acquire("s", "w", 0, null);

    StepVerifier.create(
            orchestrator.restartFromNode(
                "s", "w", "prev", "new", prepared, "trigger", Map.of(), admission))
        .verifyErrorMessage("cannot compile");

    assertThat(limited.running()).isZero();
  }
}
