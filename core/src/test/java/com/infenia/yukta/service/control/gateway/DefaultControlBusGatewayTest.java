// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.model.control.OnLimit;
import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.model.execution.WorkflowProgress;
import com.infenia.yukta.model.workflow.PreparedWorkflow;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.model.workflow.WorkflowEdge;
import com.infenia.yukta.model.workflow.WorkflowNode;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.DisableStepModeCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.EnableStepModeCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.PauseNodeCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.PauseWorkflowCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.RestartCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.RestartFromNodeCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.ResumeNodeCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.ResumeWorkflowCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.SkipNodeCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.StepNodeCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.StopNodeCommand;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.StopWorkflowCommand;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.control.StopMode;
import com.infenia.yukta.service.ExecutionRejectedException;
import com.infenia.yukta.service.archive.ExecutionArchive;
import com.infenia.yukta.service.archive.ExecutionArchiveFixture;
import com.infenia.yukta.service.control.ControlBusService;
import com.infenia.yukta.service.orchestrator.WorkflowOrchestrator;
import com.infenia.yukta.service.orchestrator.tracker.DefaultTaskTrackerService;
import com.infenia.yukta.service.runtime.AdmissionKeys;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.ExecutionScheduler;
import com.infenia.yukta.service.runtime.ExecutionSchedulerFixture;
import com.infenia.yukta.service.runtime.factory.ExecutionControlFactory;
import com.infenia.yukta.service.runtime.store.ExecutionControlStore;
import com.infenia.yukta.service.runtime.store.InMemoryExecutionControlStore;
import com.infenia.yukta.service.runtime.valve.ReactiveControlValve;
import com.infenia.yukta.service.workflow.store.PreparedWorkflowCache;
import com.infenia.yukta.service.workflow.store.WorkflowDefinitionStore;
import com.infenia.yukta.testing.Fixtures;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@SuppressWarnings({
  "PMD.AvoidDuplicateLiterals",
  "PMD.CouplingBetweenObjects",
  "PMD.CyclomaticComplexity",
  "PMD.ExcessiveImports",
  "PMD.LinguisticNaming",
  "PMD.TooManyMethods",
  "PMD.TooManyStaticImports"
})
@ExtendWith(MockitoExtension.class)
@NoArgsConstructor
@ExpectedErrorLog({
  "ERROR com.infenia.yukta.service.control.gateway.DefaultControlBusGateway - ",
  "ERROR com.infenia.yukta.service.control.gateway.ExecutionQueries - ",
  "ERROR com.infenia.yukta.service.control.gateway.NodeCommands - ",
  "ERROR com.infenia.yukta.service.control.gateway.RestartCoordinator - ",
  "ERROR com.infenia.yukta.service.control.gateway.WorkflowStarter - ",
  "ERROR com.infenia.yukta.service.runtime.RunLauncher - "
})
class DefaultControlBusGatewayTest {

  @Mock private ControlBusService controlBusService;
  @Mock private DefaultTaskTrackerService taskTracker;
  @Mock private ExecutionControlStore executionControlStore;
  @Mock private WorkflowOrchestrator orchestrator;
  @Mock private WorkflowDefinitionStore workflowDefinitionStore;
  @Mock private PreparedWorkflowCache preparedWorkflowCache;

  private DefaultControlBusGateway gateway;

  private final ExecutionArchive archive = ExecutionArchiveFixture.create();

  @BeforeEach
  void setUp() {
    gateway =
        new DefaultControlBusGateway(
            controlBusService,
            taskTracker,
            executionControlStore,
            archive,
            orchestrator,
            workflowDefinitionStore,
            preparedWorkflowCache,
            ExecutionSchedulerFixture.create(
                0, 0, 100, OnLimit.QUEUE, java.time.Duration.ofSeconds(30)),
            StartIdempotencyFixture.create(java.time.Duration.ofMinutes(10)),
            new com.infenia.yukta.service.log.InMemoryExecutionLogStore());
  }

  // --- Plugin & Message Management Tests ---

  @Test
  void executeCommand_validMessage_delegatesToControlBusService() {
    // Given
    final Message<PauseWorkflowCommand> signal =
        DefaultMessage.create(null, new PauseWorkflowCommand("run-1"));
    when(controlBusService.emit(signal)).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.executeCommand(signal);

    // Then
    StepVerifier.create(result).verifyComplete();
    verify(controlBusService).emit(signal);
  }

  @Test
  void executeCommand_rejectedBySupervisor_propagatesTheRefusal() {
    final Message<PauseWorkflowCommand> signal =
        DefaultMessage.create(null, new PauseWorkflowCommand("run-1"));
    when(controlBusService.emit(signal))
        .thenReturn(
            Mono.error(new com.infenia.yukta.service.review.ControlRejectedException("no")));

    StepVerifier.create(gateway.executeCommand(signal))
        .verifyError(com.infenia.yukta.service.review.ControlRejectedException.class);
  }

  @Test
  void executeCommand_parkedForApproval_propagatesTheNotice() {
    final Message<PauseWorkflowCommand> signal =
        DefaultMessage.create(null, new PauseWorkflowCommand("run-1"));
    when(controlBusService.emit(signal))
        .thenReturn(
            Mono.error(
                new com.infenia.yukta.service.review.ControlAwaitingApprovalException(
                    "r1", "why", null)));

    StepVerifier.create(gateway.executeCommand(signal))
        .verifyError(com.infenia.yukta.service.review.ControlAwaitingApprovalException.class);
  }

  @Test
  void executeCommand_unexpectedFailure_propagatesTheError() {
    final Message<PauseWorkflowCommand> signal =
        DefaultMessage.create(null, new PauseWorkflowCommand("run-1"));
    when(controlBusService.emit(signal)).thenReturn(Mono.error(new IllegalArgumentException("x")));

    StepVerifier.create(gateway.executeCommand(signal)).verifyError(IllegalArgumentException.class);
  }

  @Test
  void sendCommand_validInputs_delegatesToControlBusService() {
    // Given
    final String workflowId = "workflow-1";
    liveRun("s1", workflowId, "run-1");
    final String nodeId = "node-1";
    final Message<?> command = DefaultMessage.create(null, "command-payload");
    final Message<?> response = DefaultMessage.create(null, "response-payload");
    when(controlBusService.sendCommand(workflowId, "run-1", nodeId, command))
        .thenReturn(Mono.just(response));

    // When
    final Mono<Message<?>> result = gateway.sendCommand("s1", workflowId, null, nodeId, command);

    // Then
    StepVerifier.create(result).expectNext(response).verifyComplete();
    verify(controlBusService).sendCommand(workflowId, "run-1", nodeId, command);
  }

  @Test
  void compileAndCacheWorkflow_validInputs_delegatesToControlBusService() {
    // Given
    final String sessionId = "session-1";
    final WorkflowDefinition definition =
        Fixtures.workflow("workflow-1", "description", List.of(), List.of());
    when(orchestrator.prepareWorkflow(definition))
        .thenReturn(Mono.just(mock(PreparedWorkflow.class)));
    when(workflowDefinitionStore.find(sessionId, "workflow-1")).thenReturn(Mono.just(definition));

    // When
    final Mono<Void> result = gateway.compileAndCacheWorkflow(sessionId, definition);

    // Then
    StepVerifier.create(result).verifyComplete();
    verify(preparedWorkflowCache).put(eq(sessionId), eq("workflow-1"), any());
    verify(preparedWorkflowCache, times(1)).invalidate(sessionId, "workflow-1");
  }

  @Test
  void compileAndCacheWorkflow_whenTheStoredDefinitionMovedOn_dropsTheCachedEntry() {
    final WorkflowDefinition older = Fixtures.workflow("workflow-1", "older", List.of(), List.of());
    final WorkflowDefinition newer = Fixtures.workflow("workflow-1", "newer", List.of(), List.of());
    when(orchestrator.prepareWorkflow(older)).thenReturn(Mono.just(mock(PreparedWorkflow.class)));
    when(workflowDefinitionStore.find("session-1", "workflow-1")).thenReturn(Mono.just(newer));

    StepVerifier.create(gateway.compileAndCacheWorkflow("session-1", older)).verifyComplete();

    verify(preparedWorkflowCache, times(2)).invalidate("session-1", "workflow-1");
  }

  @Test
  void compileAndCacheWorkflow_whenTheDefinitionWasRemoved_dropsTheCachedEntry() {
    final WorkflowDefinition definition =
        Fixtures.workflow("workflow-1", "gone", List.of(), List.of());
    when(orchestrator.prepareWorkflow(definition))
        .thenReturn(Mono.just(mock(PreparedWorkflow.class)));
    when(workflowDefinitionStore.find("session-1", "workflow-1")).thenReturn(Mono.empty());

    StepVerifier.create(gateway.compileAndCacheWorkflow("session-1", definition)).verifyComplete();

    verify(preparedWorkflowCache, times(2)).invalidate("session-1", "workflow-1");
  }

  /**
   * Stubs an {@link ExecutionControl} registered under {@code executionId} whose {@code
   * nodePauseValves()} contains {@code nodeId}, satisfying the node-existence check shared by the
   * pause/resume/stop/skip node operations.
   */
  private ExecutionControl stubNodeExists(final String executionId, final String nodeId) {
    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.nodePauseValves()).thenReturn(Map.of(nodeId, mock(ReactiveControlValve.class)));
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.of(control));
    return control;
  }

  /** Stubs an {@link ExecutionControl} registered under {@code executionId} with no nodes. */
  private void stubNoNodes(final String executionId) {
    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.nodePauseValves()).thenReturn(Map.of());
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.of(control));
  }

  // --- Execution Control Command Tests ---

  @Test
  void pauseWorkflow_validExecutionId_emitsPauseCommand() {
    // Given
    final String executionId = "exec-1";
    final ExecutionControl control = mock(ExecutionControl.class);
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.of(control));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.pauseWorkflow(executionId);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.payload()).isInstanceOf(PauseWorkflowCommand.class);
    final PauseWorkflowCommand cmd = (PauseWorkflowCommand) emittedMessage.payload();
    assertThat(cmd.executionId()).isEqualTo(executionId);
    assertThat(emittedMessage.sourceNodeId()).isEqualTo("CONTROL_BUS");
  }

  @Test
  void resumeWorkflow_validExecutionId_emitsResumeCommand() {
    // Given
    final String executionId = "exec-2";
    final ExecutionControl control = mock(ExecutionControl.class);
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.of(control));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.resumeWorkflow(executionId);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.payload()).isInstanceOf(ResumeWorkflowCommand.class);
    final ResumeWorkflowCommand cmd = (ResumeWorkflowCommand) emittedMessage.payload();
    assertThat(cmd.executionId()).isEqualTo(executionId);
  }

  @Test
  void pauseWorkflow_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-pause-not-found";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<Void> result = gateway.pauseWorkflow(executionId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void resumeWorkflow_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-resume-not-found";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<Void> result = gateway.resumeWorkflow(executionId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void pauseNode_validInputs_emitsPauseNodeCommand() {
    // Given
    final String executionId = "exec-3";
    final String nodeId = "node-2";
    stubNodeExists(executionId, nodeId);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.pauseNode(executionId, nodeId);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.payload()).isInstanceOf(PauseNodeCommand.class);
    final PauseNodeCommand cmd = (PauseNodeCommand) emittedMessage.payload();
    assertThat(cmd.executionId()).isEqualTo(executionId);
    assertThat(cmd.nodeId()).isEqualTo(nodeId);
  }

  @Test
  void resumeNode_validInputs_emitsResumeNodeCommand() {
    // Given
    final String executionId = "exec-4";
    final String nodeId = "node-3";
    stubNodeExists(executionId, nodeId);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.resumeNode(executionId, nodeId);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.payload()).isInstanceOf(ResumeNodeCommand.class);
    final ResumeNodeCommand cmd = (ResumeNodeCommand) emittedMessage.payload();
    assertThat(cmd.executionId()).isEqualTo(executionId);
    assertThat(cmd.nodeId()).isEqualTo(nodeId);
  }

  @Test
  void pauseNode_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-pause-node-not-found";
    final String nodeId = "node-x";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<Void> result = gateway.pauseNode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void resumeNode_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-resume-node-not-found";
    final String nodeId = "node-x";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<Void> result = gateway.resumeNode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void pauseNode_nodeNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-6";
    final String nodeId = "missing-node";
    stubNoNodes(executionId);

    // When
    final Mono<Void> result = gateway.pauseNode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Node not found")
                && err.getMessage().contains(nodeId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void resumeNode_nodeNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-7";
    final String nodeId = "missing-node";
    stubNoNodes(executionId);

    // When
    final Mono<Void> result = gateway.resumeNode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Node not found")
                && err.getMessage().contains(nodeId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void pauseNodeAndResumeNode_realExecutionControl_validatesAgainstActualNodePauseValves() {
    // Given - a real ExecutionControl built by the real factory, registered in a real registry,
    // so the node-existence check exercises the actual nodePauseValves() population logic
    // instead of a hand-shaped mock.
    final WorkflowNode node1 = new WorkflowNode("n1", "t", null);
    final WorkflowNode node2 = new WorkflowNode("n2", "t", null);
    final PreparedWorkflow prepared =
        new PreparedWorkflow(
            List.of(new WorkflowEdge("n1", "n2", null)),
            Map.of("n1", List.of(node2), "n2", List.of()),
            Map.of("n1", List.of(), "n2", List.of(node1)),
            Map.of(),
            List.of(node1, node2),
            (id, payload) -> Mono.empty());
    final String executionId = "exec-real";
    final ExecutionControl control =
        new ExecutionControlFactory()
            .create("session-1", "workflow-1", executionId, prepared, Map.of());
    final ExecutionControlStore realRegistry = new InMemoryExecutionControlStore();
    realRegistry.save(control);
    final DefaultControlBusGateway realGateway =
        new DefaultControlBusGateway(
            controlBusService,
            taskTracker,
            realRegistry,
            ExecutionArchiveFixture.create(),
            orchestrator,
            workflowDefinitionStore,
            preparedWorkflowCache,
            ExecutionSchedulerFixture.create(
                0, 0, 100, OnLimit.QUEUE, java.time.Duration.ofSeconds(30)),
            StartIdempotencyFixture.create(java.time.Duration.ofMinutes(10)),
            new com.infenia.yukta.service.log.InMemoryExecutionLogStore());
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When / Then - a real, existing node succeeds
    StepVerifier.create(realGateway.pauseNode(executionId, "n1")).verifyComplete();
    StepVerifier.create(realGateway.resumeNode(executionId, "n2")).verifyComplete();
    verify(controlBusService, times(2)).emit(any());

    // When / Then - a node absent from the real topological order is rejected
    StepVerifier.create(realGateway.pauseNode(executionId, "unknown-node"))
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Node not found")
                && err.getMessage().contains("unknown-node"))
        .verify();
  }

  @Test
  void stopNode_normalStop_emitsStopCommandWithElevatedPriority() {
    // Given
    final String executionId = "exec-5";
    final String nodeId = "node-4";
    final boolean immediate = false;
    final String reason = "test reason";
    stubNodeExists(executionId, nodeId);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.stopNode(executionId, nodeId, immediate, reason);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.payload()).isInstanceOf(StopNodeCommand.class);
    final StopNodeCommand cmd = (StopNodeCommand) emittedMessage.payload();
    assertThat(cmd.executionId()).isEqualTo(executionId);
    assertThat(cmd.nodeId()).isEqualTo(nodeId);
    assertThat(cmd.immediate()).isEqualTo(immediate);
    assertThat(cmd.reason()).isEqualTo(reason);
  }

  @Test
  void stopNode_immediateStop_emitsStopCommandWithImmediateFlag() {
    // Given
    final String executionId = "exec-6";
    final String nodeId = "node-5";
    final boolean immediate = true;
    final String reason = "immediate stop";
    stubNodeExists(executionId, nodeId);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.stopNode(executionId, nodeId, immediate, reason);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    final StopNodeCommand cmd = (StopNodeCommand) emittedMessage.payload();
    assertThat(cmd.immediate()).isTrue();
  }

  // --- stopWorkflow Tests ---

  @Test
  void stopWorkflow_activeExecutionFound_stopsAllAndReturnsExecutionIds() {
    // Given
    final String sessionId = "sess-stop-wf";
    final String workflowId = "wf-stop";
    final String executionId = "exec-to-stop";
    final String reason = "User requested stop";

    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.executionId()).thenReturn(executionId);
    when(executionControlStore.findAllActiveByWorkflow(sessionId, workflowId))
        .thenReturn(List.of(control));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<List<String>> result =
        gateway.stopWorkflow(sessionId, workflowId, reason, StopMode.DRAIN);

    // Then
    StepVerifier.create(result)
        .assertNext(stoppedIds -> {
          assertThat(stoppedIds).hasSize(1).contains(executionId);
        })
        .verifyComplete();

    verify(executionControlStore).findAllActiveByWorkflow(sessionId, workflowId);
    verify(controlBusService).emit(any());
  }

  @Test
  void stopWorkflow_noActiveExecution_throwsIllegalArgumentException() {
    // Given
    final String sessionId = "sess-no-exec";
    final String workflowId = "wf-no-exec";
    final String reason = "stop";
    when(executionControlStore.findAllActiveByWorkflow(sessionId, workflowId))
        .thenReturn(List.of());

    // When
    final Mono<List<String>> result =
        gateway.stopWorkflow(sessionId, workflowId, reason, StopMode.DRAIN);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("No active execution found")
                && err.getMessage().contains(sessionId)
                && err.getMessage().contains(workflowId))
        .verify();
  }

  @Test
  void stopExecution_validInputs_emitsStopCommand() {
    // Given
    final String executionId = "exec-to-stop";
    final String reason = "User requested stop";

    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.executionId()).thenReturn(executionId);
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.of(control));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.stopExecution(executionId, reason, StopMode.DRAIN);

    // Then
    StepVerifier.create(result)
        .assertNext(stoppedId -> assertThat(stoppedId).isEqualTo(executionId))
        .verifyComplete();

    verify(executionControlStore).findByExecutionId(executionId);
    verify(controlBusService).emit(any());
  }

  @Test
  void stopExecution_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-not-found";
    final String reason = "stop";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<String> result = gateway.stopExecution(executionId, reason, StopMode.DRAIN);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
  }

  @Test
  void stopExecution_noHandleButTrackerStillRunning_finishesTheRunAsStopped() {
    final String executionId = "exec-orphan";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());
    when(taskTracker.getProgressByExecutionId(executionId))
        .thenReturn(
            Fixtures.workflowProgress(
                executionId, "sess", "wf", RunStatus.RUNNING, List.of(), null, null));
    when(taskTracker.finishWorkflow(executionId, RunStatus.CANCELLED)).thenReturn(Mono.empty());
    final List<com.infenia.yukta.security.AuditRecord> sunk = new ArrayList<>();
    gateway.setAuditSink(sunk::add);

    StepVerifier.create(gateway.stopExecution(executionId, "stop", StopMode.DRAIN))
        .expectNext(executionId)
        .verifyComplete();

    verify(taskTracker).finishWorkflow(executionId, RunStatus.CANCELLED);
    // it changed how the run ended, so the audit says so
    assertThat(sunk)
        .singleElement()
        .satisfies(r -> {
          assertThat(r.executionId()).isEqualTo(executionId);
          assertThat(r.applied()).isTrue();
          assertThat(r.reason()).contains("stop");
        });
  }

  @Test
  void stopExecution_noHandleAndTrackerAlreadyFinal_isNotFound() {
    final String executionId = "exec-done";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());
    when(taskTracker.getProgressByExecutionId(executionId))
        .thenReturn(
            Fixtures.workflowProgress(
                executionId, "sess", "wf", RunStatus.SUCCEEDED, List.of(), null, null));

    StepVerifier.create(gateway.stopExecution(executionId, "stop", StopMode.DRAIN))
        .expectError(IllegalArgumentException.class)
        .verify();

    verify(taskTracker, never()).finishWorkflow(any(), any());
  }

  @Test
  void stopExecution_withMode_putsTheModeOnTheStopCommand() {
    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.executionId()).thenReturn("exec-kill");
    when(executionControlStore.findByExecutionId("exec-kill")).thenReturn(Optional.of(control));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    StepVerifier.create(gateway.stopExecution("exec-kill", "runaway", StopMode.KILL))
        .expectNext("exec-kill")
        .verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    assertThat(((StopWorkflowCommand) captor.getValue().payload()).mode()).isEqualTo(StopMode.KILL);
  }

  @Test
  void stopWorkflow_correctStopWorkflowCommandBuilt_withElevatedPriority() {
    // Given
    final String sessionId = "sess-cmd-build";
    final String workflowId = "wf-cmd-build";
    final String executionId = "exec-cmd";
    final String reason = "priority test";

    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.executionId()).thenReturn(executionId);
    when(executionControlStore.findAllActiveByWorkflow(sessionId, workflowId))
        .thenReturn(List.of(control));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<List<String>> result =
        gateway.stopWorkflow(sessionId, workflowId, reason, StopMode.DRAIN);

    // Then
    StepVerifier.create(result)
        .assertNext(ids -> assertThat(ids).contains(executionId))
        .verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();

    assertThat(emittedMessage.payload()).isInstanceOf(StopWorkflowCommand.class);
    final StopWorkflowCommand cmd = (StopWorkflowCommand) emittedMessage.payload();
    assertThat(cmd.executionId()).isEqualTo(executionId);
    assertThat(cmd.reason()).isEqualTo(reason);
    assertThat(emittedMessage.sourceNodeId()).isEqualTo("CONTROL_BUS");
  }

  @Test
  void stopWorkflow_multipleActiveExecutions_stopsAllWithReasons() {
    // Given
    final String sessionId = "sess-reason";
    final String workflowId = "wf-reason";
    final String executionId1 = "exec-1";
    final String executionId2 = "exec-2";
    final String reason = "Timeout exceeded";

    final ExecutionControl control1 = mock(ExecutionControl.class);
    when(control1.executionId()).thenReturn(executionId1);

    final ExecutionControl control2 = mock(ExecutionControl.class);
    when(control2.executionId()).thenReturn(executionId2);

    when(executionControlStore.findAllActiveByWorkflow(sessionId, workflowId))
        .thenReturn(List.of(control1, control2));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<List<String>> result =
        gateway.stopWorkflow(sessionId, workflowId, reason, StopMode.DRAIN);

    // Then
    StepVerifier.create(result)
        .assertNext(ids -> {
          assertThat(ids).hasSize(2).contains(executionId1, executionId2);
        })
        .verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService, times(2)).emit(captor.capture());
    final List<Message<?>> allMessages = captor.getAllValues();
    for (final Message<?> msg : allMessages) {
      final StopWorkflowCommand cmd = (StopWorkflowCommand) msg.payload();
      assertThat(cmd.reason()).isEqualTo(reason);
    }
  }

  @Test
  void stopWorkflow_executeCommandFails_propagatesError() {
    // Given
    final String sessionId = "sess-fail";
    final String workflowId = "wf-fail";
    final String executionId = "exec-fail";
    final String reason = "should fail";

    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.executionId()).thenReturn(executionId);
    when(executionControlStore.findAllActiveByWorkflow(sessionId, workflowId))
        .thenReturn(List.of(control));

    final RuntimeException testError = new RuntimeException("Command execution failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<List<String>> result =
        gateway.stopWorkflow(sessionId, workflowId, reason, StopMode.DRAIN);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void stopWorkflow_sessionAndWorkflowIdsPassed_queriesRegistryCorrectly() {
    // Given
    final String sessionId = "sess-registry";
    final String workflowId = "wf-registry";
    final String executionId = "exec-registry";
    final String reason = "registry test";

    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.executionId()).thenReturn(executionId);
    when(executionControlStore.findAllActiveByWorkflow(sessionId, workflowId))
        .thenReturn(List.of(control));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<List<String>> result =
        gateway.stopWorkflow(sessionId, workflowId, reason, StopMode.DRAIN);

    // Then
    StepVerifier.create(result).assertNext(ids -> assertThat(ids).isNotNull()).verifyComplete();

    verify(executionControlStore).findAllActiveByWorkflow(sessionId, workflowId);
  }

  @Test
  void skipNode_skipTrue_emitsSkipCommand() {
    // Given
    final String executionId = "exec-7";
    final String nodeId = "node-6";
    final boolean skip = true;
    stubNodeExists(executionId, nodeId);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.skipNode(executionId, nodeId, skip);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.payload()).isInstanceOf(SkipNodeCommand.class);
    final SkipNodeCommand cmd = (SkipNodeCommand) emittedMessage.payload();
    assertThat(cmd.skip()).isTrue();
  }

  @Test
  void skipNode_skipFalse_emitsUnskipCommand() {
    // Given
    final String executionId = "exec-8";
    final String nodeId = "node-7";
    final boolean skip = false;
    stubNodeExists(executionId, nodeId);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.skipNode(executionId, nodeId, skip);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    final SkipNodeCommand cmd = (SkipNodeCommand) emittedMessage.payload();
    assertThat(cmd.skip()).isFalse();
  }

  @Test
  void enableStepMode_validInputs_emitsEnableStepModeCommand() {
    // Given
    final String executionId = "exec-9";
    final String nodeId = "node-8";
    stubNodeExists(executionId, nodeId);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.enableStepMode(executionId, nodeId);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.payload()).isInstanceOf(EnableStepModeCommand.class);
    final EnableStepModeCommand cmd = (EnableStepModeCommand) emittedMessage.payload();
    assertThat(cmd.executionId()).isEqualTo(executionId);
    assertThat(cmd.nodeId()).isEqualTo(nodeId);
  }

  @Test
  void disableStepMode_validInputs_emitsDisableStepModeCommand() {
    // Given
    final String executionId = "exec-10";
    final String nodeId = "node-9";
    stubNodeExists(executionId, nodeId);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.disableStepMode(executionId, nodeId);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.payload()).isInstanceOf(DisableStepModeCommand.class);
    final DisableStepModeCommand cmd = (DisableStepModeCommand) emittedMessage.payload();
    assertThat(cmd.executionId()).isEqualTo(executionId);
    assertThat(cmd.nodeId()).isEqualTo(nodeId);
  }

  @Test
  void stepNode_validInputs_emitsStepNodeCommand() {
    // Given
    final String executionId = "exec-11";
    final String nodeId = "node-10";
    stubNodeExists(executionId, nodeId);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.stepNode(executionId, nodeId);

    // Then
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.payload()).isInstanceOf(StepNodeCommand.class);
    final StepNodeCommand cmd = (StepNodeCommand) emittedMessage.payload();
    assertThat(cmd.executionId()).isEqualTo(executionId);
    assertThat(cmd.nodeId()).isEqualTo(nodeId);
  }

  @Test
  void restartWorkflow_processorCompletesSuccess_returnsRealNewExecutionId() {
    // Given
    final String executionId = "exec-12";
    when(executionControlStore.findByExecutionId(executionId))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.restartWorkflow(executionId);

    // Then — the Mono does not complete until the processor reports success
    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    StepVerifier.create(result)
        .then(() -> {
          verify(controlBusService).emit(captor.capture());
          final RestartCommand cmd = (RestartCommand) captor.getValue().payload();
          assertThat(cmd.executionId()).isEqualTo(executionId);
          gateway.completeRestartSuccess(cmd.newExecutionId());
        })
        .assertNext(newExecId -> {
          assertThat(newExecId).isNotNull().isNotEqualTo(executionId);
          UUID.fromString(newExecId);
        })
        .verifyComplete();
  }

  @Test
  void restartWorkflow_repeatedWithinWindow_returnsFirstNewExecutionId() {
    final String executionId = "exec-14";
    when(executionControlStore.findByExecutionId(executionId))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());
    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);

    final java.util.concurrent.atomic.AtomicReference<String> first =
        new java.util.concurrent.atomic.AtomicReference<>();
    StepVerifier.create(gateway.restartWorkflow(executionId))
        .then(() -> {
          verify(controlBusService).emit(captor.capture());
          first.set(((RestartCommand) captor.getValue().payload()).newExecutionId());
          gateway.completeRestartSuccess(first.get());
        })
        .assertNext(id -> assertThat(id).isEqualTo(first.get()))
        .verifyComplete();

    // A repeat (the caller never saw the answer) must not restart again while the run is live.
    when(executionControlStore.findByExecutionId(first.get()))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    StepVerifier.create(gateway.restartWorkflow(executionId))
        .assertNext(id -> assertThat(id).isEqualTo(first.get()))
        .verifyComplete();
    verify(controlBusService).emit(any());
  }

  @Test
  void restartWorkflow_repeatedAfterNewRunFinished_startsAnotherRun() {
    final String executionId = "exec-15";
    when(executionControlStore.findByExecutionId(executionId))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());
    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);

    // The first restart's run is no longer registered (it finished), so a second restart is new.
    StepVerifier.create(gateway.restartWorkflow(executionId))
        .then(() -> {
          verify(controlBusService).emit(captor.capture());
          gateway.completeRestartSuccess(
              ((RestartCommand) captor.getValue().payload()).newExecutionId());
        })
        .expectNextCount(1)
        .verifyComplete();
    StepVerifier.create(gateway.restartWorkflow(executionId))
        .then(() -> {
          verify(controlBusService, times(2)).emit(captor.capture());
          gateway.completeRestartSuccess(
              ((RestartCommand) captor.getValue().payload()).newExecutionId());
        })
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void restartFromNode_processorCompletesSuccess_returnsRealNewExecutionId() {
    // Given
    final String executionId = "exec-13";
    final String fromNodeId = "node-11";
    when(executionControlStore.findByExecutionId(executionId))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.restartFromNode(executionId, fromNodeId);

    // Then
    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    final java.util.concurrent.atomic.AtomicReference<String> expectedNewExecutionId =
        new java.util.concurrent.atomic.AtomicReference<>();
    StepVerifier.create(result)
        .then(() -> {
          verify(controlBusService).emit(captor.capture());
          final RestartFromNodeCommand cmd = (RestartFromNodeCommand) captor.getValue().payload();
          assertThat(cmd.executionId()).isEqualTo(executionId);
          assertThat(cmd.fromNodeId()).isEqualTo(fromNodeId);
          expectedNewExecutionId.set(cmd.newExecutionId());
          gateway.completeRestartSuccess(cmd.newExecutionId());
        })
        .assertNext(newExecId -> assertThat(newExecId).isEqualTo(expectedNewExecutionId.get()))
        .verifyComplete();
  }

  @Test
  void restartWorkflow_processorCompletesFailure_propagatesRealError() {
    // Given: execution exists at gateway-check time, but the async processor later reports a
    // failure (e.g. it disappeared from the registry between the gateway's check and the
    // processor's own lookup) — a distinct scenario from restartWorkflow_executionNotFound_*
    // below, which fails fast at the gateway without ever emitting a command.
    final String executionId = "exec-processor-fails";
    final RuntimeException notFound =
        new IllegalArgumentException("Execution not found: " + executionId);
    when(executionControlStore.findByExecutionId(executionId))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.restartWorkflow(executionId);

    // Then
    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    StepVerifier.create(result)
        .then(() -> {
          verify(controlBusService).emit(captor.capture());
          final RestartCommand cmd = (RestartCommand) captor.getValue().payload();
          gateway.completeRestartFailure(cmd.newExecutionId(), notFound);
        })
        .expectErrorMatches(err -> err.equals(notFound))
        .verify();
  }

  @Test
  void restartWorkflow_processorNeverCompletes_timesOut() {
    // Given
    final String executionId = "exec-timeout";
    when(executionControlStore.findByExecutionId(executionId))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.restartWorkflow(executionId);

    // Then — nothing ever calls completeRestartSuccess/Failure
    StepVerifier.withVirtualTime(() -> result)
        .thenAwait(java.time.Duration.ofSeconds(31))
        .expectError(java.util.concurrent.TimeoutException.class)
        .verify();
  }

  @Test
  void restartWorkflow_executionNotFound_failsImmediatelyWithoutEmittingOrWaiting() {
    // Given: no active execution registered — the gateway must fail fast with the real
    // "Execution not found" error instead of emitting a command and waiting up to
    // RESTART_TIMEOUT for a completion that DirectiveDispatcher will never produce (it
    // short-circuits to Mono.empty() before ever invoking the restart processor when the
    // execution isn't found).
    final String executionId = "exec-not-found";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<String> result = gateway.restartWorkflow(executionId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().equals("Execution not found: " + executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void restartFromNode_executionNotFound_failsImmediatelyWithoutEmittingOrWaiting() {
    // Given
    final String executionId = "exec-not-found";
    final String fromNodeId = "node-1";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<String> result = gateway.restartFromNode(executionId, fromNodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().equals("Execution not found: " + executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void completeRestartSuccess_unknownNewExecutionId_isNoOp() {
    // No pending sink registered for this ID — must not throw
    assertThatCode(() -> gateway.completeRestartSuccess("never-registered"))
        .doesNotThrowAnyException();
  }

  @Test
  void completeRestartFailure_unknownNewExecutionId_isNoOp() {
    // No pending sink registered for this ID — must not throw
    assertThatCode(
            () -> gateway.completeRestartFailure("never-registered", new RuntimeException("late")))
        .doesNotThrowAnyException();
  }

  // --- Observability Tests ---

  @Test
  void watchExecution_validExecutionId_delegatesToTaskTracker() {
    // Given
    final String executionId = "exec-14";
    final WorkflowProgress progress =
        Fixtures.workflowProgress("exec", "sess", "wf", RunStatus.RUNNING, List.of(), null, null);
    when(taskTracker.getStatusStream(executionId, true)).thenReturn(Flux.just(progress));

    // When
    final Flux<WorkflowProgress> result = gateway.watchExecution(executionId, true);

    // Then
    StepVerifier.create(result).expectNext(progress).verifyComplete();
    verify(taskTracker).getStatusStream(executionId, true);
  }

  @Test
  void watchLogs_validExecutionId_delegatesToTaskTracker() {
    // Given
    final String sessionId = "session-1";
    final String executionId = "exec-15";
    final String logLine = "test log";
    when(taskTracker.getLogStream(executionId)).thenReturn(Flux.just(logLine));

    // When
    final Flux<String> result = gateway.watchLogs(sessionId, executionId);

    // Then
    StepVerifier.create(result).expectNext(logLine).verifyComplete();
    verify(taskTracker).getLogStream(executionId);
  }

  @Test
  void getCurrentProgress_validExecutionId_delegatesToTaskTracker() {
    // Given
    final String executionId = "exec-16";
    final WorkflowProgress progress = mock(WorkflowProgress.class);
    when(taskTracker.getProgressByExecutionId(executionId)).thenReturn(progress);

    // When
    final WorkflowProgress result = gateway.getCurrentProgress(executionId);

    // Then
    assertThat(result).isEqualTo(progress);
    verify(taskTracker).getProgressByExecutionId(executionId);
  }

  @Test
  void getProgress_sessionAndExecution_delegatesToSessionScopedTrackerLookup() {
    final WorkflowProgress progress = mock(WorkflowProgress.class);
    when(taskTracker.getProgress("session-1", "exec-17")).thenReturn(progress);

    assertThat(gateway.getProgress("session-1", "exec-17")).isEqualTo(progress);
    verify(taskTracker).getProgress("session-1", "exec-17");
  }

  @Test
  void getHistory_validSessionId_delegatesToTaskTracker() {
    // Given
    final String sessionId = "session-2";
    final WorkflowExecutionSummary summary = mock(WorkflowExecutionSummary.class);
    final List<WorkflowExecutionSummary> history = List.of(summary);
    when(taskTracker.getHistory(sessionId)).thenReturn(Mono.just(history));

    // When
    final Mono<List<WorkflowExecutionSummary>> result = gateway.getHistory(sessionId);

    // Then
    StepVerifier.create(result)
        .assertNext(actual -> assertThat(actual).isEqualTo(history))
        .verifyComplete();
    verify(taskTracker).getHistory(sessionId);
  }

  @Test
  void getHistory_validSessionAndWorkflowId_delegatesToTaskTracker() {
    // Given
    final String sessionId = "session-2b";
    final String workflowId = "workflow-2b";
    final WorkflowExecutionSummary summary = mock(WorkflowExecutionSummary.class);
    final List<WorkflowExecutionSummary> history = List.of(summary);
    when(taskTracker.getHistory(sessionId, workflowId)).thenReturn(Mono.just(history));

    // When
    final Mono<List<WorkflowExecutionSummary>> result = gateway.getHistory(sessionId, workflowId);

    // Then
    StepVerifier.create(result)
        .assertNext(actual -> assertThat(actual).isEqualTo(history))
        .verifyComplete();
    verify(taskTracker).getHistory(sessionId, workflowId);
  }

  @Test
  void executeCommand_validCommand_delegatesToEmit() {
    // Given
    final PauseWorkflowCommand command = new PauseWorkflowCommand("exec-22");
    final Message<PauseWorkflowCommand> cmdMessage = DefaultMessage.create(null, command);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.executeCommand(cmdMessage);

    // Then
    StepVerifier.create(result).verifyComplete();
    verify(controlBusService).emit(any());
  }

  @Test
  void buildCommand_createsMessageWithCorrectProperties() {
    // This test verifies the buildCommand method is executed
    // by testing that control commands create proper messages
    final String executionId = "exec-build-cmd";
    final ExecutionControl control = mock(ExecutionControl.class);
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.of(control));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.pauseWorkflow(executionId);

    // Then - verify the message has correct properties
    StepVerifier.create(result).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService).emit(captor.capture());
    final Message<?> emittedMessage = captor.getValue();
    assertThat(emittedMessage.sourceNodeId()).isEqualTo("CONTROL_BUS");
  }

  @Test
  void pauseWorkflow_emitError_logsErrorAndPropagates() {
    // Given
    final String executionId = "exec-error";
    final ExecutionControl control = mock(ExecutionControl.class);
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.of(control));
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.pauseWorkflow(executionId);

    // Then - error should be propagated
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void resumeWorkflow_emitError_logsErrorAndPropagates() {
    // Given
    final String executionId = "exec-error";
    final ExecutionControl control = mock(ExecutionControl.class);
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.of(control));
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.resumeWorkflow(executionId);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void pauseNode_emitError_logsErrorAndPropagates() {
    // Given
    final String executionId = "exec-error";
    final String nodeId = "node-error";
    stubNodeExists(executionId, nodeId);
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.pauseNode(executionId, nodeId);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void resumeNode_emitError_logsErrorAndPropagates() {
    // Given
    final String executionId = "exec-error";
    final String nodeId = "node-error";
    stubNodeExists(executionId, nodeId);
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.resumeNode(executionId, nodeId);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void stopNode_emitError_logsErrorAndPropagates() {
    // Given
    final String executionId = "exec-error";
    final String nodeId = "node-error";
    stubNodeExists(executionId, nodeId);
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.stopNode(executionId, nodeId, true, "test reason");

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void stopNode_nodeNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-stop-node-not-found";
    final String nodeId = "missing-node";
    stubNoNodes(executionId);

    // When
    final Mono<Void> result = gateway.stopNode(executionId, nodeId, false, "reason");

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Node not found")
                && err.getMessage().contains(nodeId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void stopNode_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-stop-execution-not-found";
    final String nodeId = "node-x";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<Void> result = gateway.stopNode(executionId, nodeId, false, "reason");

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void skipNode_emitError_logsErrorAndPropagates() {
    // Given
    final String executionId = "exec-error";
    final String nodeId = "node-error";
    stubNodeExists(executionId, nodeId);
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.skipNode(executionId, nodeId, true);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void skipNode_nodeNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-skip-node-not-found";
    final String nodeId = "missing-node";
    stubNoNodes(executionId);

    // When
    final Mono<Void> result = gateway.skipNode(executionId, nodeId, true);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Node not found")
                && err.getMessage().contains(nodeId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void skipNode_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-skip-execution-not-found";
    final String nodeId = "node-x";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<Void> result = gateway.skipNode(executionId, nodeId, true);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void enableStepMode_emitError_logsErrorAndPropagates() {
    // Given
    final String executionId = "exec-error";
    final String nodeId = "node-error";
    stubNodeExists(executionId, nodeId);
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.enableStepMode(executionId, nodeId);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void disableStepMode_emitError_logsErrorAndPropagates() {
    // Given
    final String executionId = "exec-error";
    final String nodeId = "node-error";
    stubNodeExists(executionId, nodeId);
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.disableStepMode(executionId, nodeId);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void stepNode_emitError_logsErrorAndPropagates() {
    // Given
    final String executionId = "exec-error";
    final String nodeId = "node-error";
    stubNodeExists(executionId, nodeId);
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.stepNode(executionId, nodeId);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void enableStepMode_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-step-enable-not-found";
    final String nodeId = "node-x";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<Void> result = gateway.enableStepMode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void enableStepMode_nodeNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-step-enable-node-not-found";
    final String nodeId = "missing-node";
    stubNoNodes(executionId);

    // When
    final Mono<Void> result = gateway.enableStepMode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Node not found")
                && err.getMessage().contains(nodeId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void disableStepMode_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-step-disable-not-found";
    final String nodeId = "node-x";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<Void> result = gateway.disableStepMode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void disableStepMode_nodeNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-step-disable-node-not-found";
    final String nodeId = "missing-node";
    stubNoNodes(executionId);

    // When
    final Mono<Void> result = gateway.disableStepMode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Node not found")
                && err.getMessage().contains(nodeId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void stepNode_executionNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-step-node-not-found";
    final String nodeId = "node-x";
    when(executionControlStore.findByExecutionId(executionId)).thenReturn(Optional.empty());

    // When
    final Mono<Void> result = gateway.stepNode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Execution not found")
                && err.getMessage().contains(executionId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void stepNode_nodeNotFound_throwsIllegalArgumentException() {
    // Given
    final String executionId = "exec-step-node-node-not-found";
    final String nodeId = "missing-node";
    stubNoNodes(executionId);

    // When
    final Mono<Void> result = gateway.stepNode(executionId, nodeId);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Node not found")
                && err.getMessage().contains(nodeId))
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void restartWorkflow_emitError_propagatesImmediately() {
    // Given
    final String executionId = "exec-error";
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(executionControlStore.findByExecutionId(executionId))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<String> result = gateway.restartWorkflow(executionId);

    // Then
    StepVerifier.create(result).expectErrorMatches(err -> err.equals(testError)).verify();
  }

  @Test
  void restartFromNode_emitError_propagatesImmediately() {
    // Given
    final String executionId = "exec-error";
    final String fromNodeId = "node-error";
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(executionControlStore.findByExecutionId(executionId))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.error(testError));

    // When
    final Mono<String> result = gateway.restartFromNode(executionId, fromNodeId);

    // Then
    StepVerifier.create(result).expectErrorMatches(err -> err.equals(testError)).verify();
  }

  @Test
  void executeCommand_validMessage_logsAndEmits() {
    // Given
    final Message<PauseWorkflowCommand> signal =
        DefaultMessage.create(null, new PauseWorkflowCommand("run-1"));
    when(controlBusService.emit(signal)).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.executeCommand(signal);

    // Then
    StepVerifier.create(result).verifyComplete();
    verify(controlBusService).emit(signal);
  }

  @Test
  void watchExecution_validExecutionId_logsAndReturnsStream() {
    // Given
    final String executionId = "exec-watch";
    final WorkflowProgress progress =
        Fixtures.workflowProgress("exec", "sess", "wf", RunStatus.RUNNING, List.of(), null, null);
    when(taskTracker.getStatusStream(executionId, true)).thenReturn(Flux.just(progress));

    // When
    final Flux<WorkflowProgress> result = gateway.watchExecution(executionId, true);

    // Then
    StepVerifier.create(result).expectNext(progress).verifyComplete();
    verify(taskTracker).getStatusStream(executionId, true);
  }

  @Test
  void watchLogs_validExecutionId_logsAndReturnsStream() {
    // Given
    final String sessionId = "session-2";
    final String executionId = "exec-logs";
    final String logLine1 = "log line 1";
    final String logLine2 = "log line 2";
    when(taskTracker.getLogStream(executionId)).thenReturn(Flux.just(logLine1, logLine2));

    // When
    final Flux<String> result = gateway.watchLogs(sessionId, executionId);

    // Then
    StepVerifier.create(result).expectNext(logLine1, logLine2).verifyComplete();
  }

  @Test
  void getCurrentProgress_progressExists_logsAndReturnsProgress() {
    // Given
    final String executionId = "exec-progress";
    final WorkflowProgress progress = mock(WorkflowProgress.class);
    when(progress.status()).thenReturn(RunStatus.RUNNING);
    when(progress.tasks()).thenReturn(List.of());
    when(taskTracker.getProgressByExecutionId(executionId)).thenReturn(progress);

    // When
    final WorkflowProgress result = gateway.getCurrentProgress(executionId);

    // Then
    assertThat(result).isEqualTo(progress);
  }

  @Test
  void getCurrentProgress_progressNotFound_logsWarning() {
    // Given
    final String executionId = "exec-notfound";
    when(taskTracker.getProgressByExecutionId(executionId)).thenReturn(null);

    // When
    final WorkflowProgress result = gateway.getCurrentProgress(executionId);

    // Then
    assertThat(result).isNull();
  }

  @Test
  void getHistory_validSessionId_logsAndReturnsHistory() {
    // Given
    final String sessionId = "session-history";
    final WorkflowExecutionSummary summary1 = mock(WorkflowExecutionSummary.class);
    final WorkflowExecutionSummary summary2 = mock(WorkflowExecutionSummary.class);
    final List<WorkflowExecutionSummary> history = List.of(summary1, summary2);
    when(taskTracker.getHistory(sessionId)).thenReturn(Mono.just(history));

    // When
    final Mono<List<WorkflowExecutionSummary>> result = gateway.getHistory(sessionId);

    // Then
    StepVerifier.create(result)
        .assertNext(actual -> {
          assertThat(actual).isEqualTo(history);
          assertThat(actual).hasSize(2);
        })
        .verifyComplete();
  }

  @Test
  void compileAndCacheWorkflow_validInputs_logsAndCompiles() {
    // Given
    final String sessionId = "sess-compile";
    final WorkflowDefinition definition =
        Fixtures.workflow("wf-compile", "desc", List.of(), List.of());
    when(orchestrator.prepareWorkflow(definition))
        .thenReturn(Mono.just(mock(PreparedWorkflow.class)));
    when(workflowDefinitionStore.find(sessionId, "wf-compile")).thenReturn(Mono.just(definition));

    // When
    final Mono<Void> result = gateway.compileAndCacheWorkflow(sessionId, definition);

    // Then
    StepVerifier.create(result).verifyComplete();
  }

  @Test
  void executeCommand_validCommand_logsAndExecutes() {
    // Given
    final PauseWorkflowCommand command = new PauseWorkflowCommand("exec-cmd");
    final Message<PauseWorkflowCommand> cmdMessage = DefaultMessage.create(null, command);
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    // When
    final Mono<Void> result = gateway.executeCommand(cmdMessage);

    // Then
    StepVerifier.create(result).verifyComplete();
  }

  @Test
  void executeCommand_emitError_logsErrorAndPropagates() {
    // Given
    final Message<PauseWorkflowCommand> signal =
        DefaultMessage.create(null, new PauseWorkflowCommand("run-1"));
    final RuntimeException testError = new RuntimeException("Emit failed");
    when(controlBusService.emit(signal)).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.executeCommand(signal);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void sendCommand_sendError_logsErrorAndPropagates() {
    // Given
    final String workflowId = "wf-send-error";
    liveRun("s1", workflowId, "run-1");
    final String nodeId = "node-send-error";
    final Message<?> command = DefaultMessage.create(null, "cmd");
    final RuntimeException testError = new RuntimeException("Send failed");
    when(controlBusService.sendCommand(anyString(), anyString(), anyString(), any()))
        .thenReturn(Mono.error(testError));

    // When
    final Mono<Message<?>> result = gateway.sendCommand("s1", workflowId, null, nodeId, command);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void compileAndCacheWorkflow_compileError_logsErrorAndPropagates() {
    // Given
    final String sessionId = "sess-compile-error";
    final WorkflowDefinition definition =
        Fixtures.workflow("wf-error", "desc", List.of(), List.of());
    final RuntimeException testError = new RuntimeException("Compile failed");
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.error(testError));

    // When
    final Mono<Void> result = gateway.compileAndCacheWorkflow(sessionId, definition);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void watchExecution_withEmptyStream_completesWithoutItems() {
    // Given
    final String executionId = "exec-empty";
    when(taskTracker.getStatusStream(executionId, true)).thenReturn(Flux.empty());

    // When
    final Flux<WorkflowProgress> result = gateway.watchExecution(executionId, true);

    // Then
    StepVerifier.create(result).verifyComplete();
    verify(taskTracker).getStatusStream(executionId, true);
  }

  @Test
  void watchExecution_withStreamError_propagatesError() {
    // Given
    final String executionId = "exec-stream-error";
    final RuntimeException testError = new RuntimeException("Stream error");
    when(taskTracker.getStatusStream(executionId, true)).thenReturn(Flux.error(testError));

    // When
    final Flux<WorkflowProgress> result = gateway.watchExecution(executionId, true);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
    verify(taskTracker).getStatusStream(executionId, true);
  }

  @Test
  void watchLogs_withEmptyStream_completesWithoutItems() {
    // Given
    final String sessionId = "session-3";
    final String executionId = "exec-empty-logs";
    when(taskTracker.getLogStream(executionId)).thenReturn(Flux.empty());

    // When
    final Flux<String> result = gateway.watchLogs(sessionId, executionId);

    // Then
    StepVerifier.create(result).verifyComplete();
  }

  @Test
  void watchLogs_withStreamError_propagatesError() {
    // Given
    final String sessionId = "session-4";
    final String executionId = "exec-logs-error";
    final RuntimeException testError = new RuntimeException("Logs stream error");
    when(taskTracker.getLogStream(executionId)).thenReturn(Flux.error(testError));

    // When
    final Flux<String> result = gateway.watchLogs(sessionId, executionId);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void getHistory_emptyHistory_returnsEmptyList() {
    // Given
    final String sessionId = "sess-empty-history";
    when(taskTracker.getHistory(sessionId)).thenReturn(Mono.just(List.of()));

    // When
    final Mono<List<WorkflowExecutionSummary>> result = gateway.getHistory(sessionId);

    // Then
    StepVerifier.create(result).assertNext(actual -> assertThat(actual).isEmpty()).verifyComplete();
  }

  // --- startWorkflow Tests ---

  @Test
  void startWorkflow_definitionReplacedWhilePreparing_isNotCached() {
    final String sessionId = "sess-stale";
    final String workflowId = "wf-stale";
    final WorkflowDefinition old = Fixtures.workflow(workflowId, "old", List.of(), List.of());
    final WorkflowDefinition replaced = Fixtures.workflow(workflowId, "new", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);

    // loaded as "old"; by the time preparation is done the stored definition is "new"
    when(workflowDefinitionStore.find(sessionId, workflowId))
        .thenReturn(Mono.just(old), Mono.just(replaced));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(old)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenReturn(Mono.empty());

    StepVerifier.create(gateway.startWorkflow(sessionId, workflowId, Map.of(), null))
        .expectNextCount(1)
        .verifyComplete();

    verify(preparedWorkflowCache, never()).put(any(), any(), any(), any());
    verify(orchestrator)
        .execute(eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any());
  }

  @Test
  void startWorkflow_pinnedVersion_runsItAndSkipsCache() {
    final String sessionId = "sess-pin";
    final String workflowId = "wf-pin";
    final WorkflowDefinition old = Fixtures.workflow(workflowId, "old", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);

    when(workflowDefinitionStore.findRevision(sessionId, workflowId, "0001-a"))
        .thenReturn(Mono.just(old));
    when(orchestrator.prepareWorkflow(old)).thenReturn(Mono.just(preparedWorkflow));
    when(workflowDefinitionStore.find(sessionId, workflowId))
        .thenReturn(Mono.just(Fixtures.workflow(workflowId, "current", List.of(), List.of())));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenReturn(Mono.empty());

    StepVerifier.create(
            gateway.startWorkflow(sessionId, workflowId, Map.of("yukta.version", "0001-a"), null))
        .expectNextCount(1)
        .verifyComplete();

    verify(preparedWorkflowCache, never())
        .get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class));
    verify(preparedWorkflowCache, never()).put(any(), any(), any(), any());
  }

  @Test
  void startWorkflow_unusablePin_runsTheCurrentVersion() {
    final String sessionId = "sess-nopin";
    final String workflowId = "wf-nopin";
    final WorkflowDefinition current =
        Fixtures.workflow(workflowId, "current", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);
    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(current));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(current)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), any(), any()))
        .thenReturn(Mono.empty());

    for (final Map<String, Object> payload :
        java.util.Arrays.<Map<String, Object>>asList(
            null, Map.of("yukta.version", 5), Map.of("yukta.version", " "))) {
      StepVerifier.create(gateway.startWorkflow(sessionId, workflowId, payload, null))
          .expectNextCount(1)
          .verifyComplete();
    }

    verify(workflowDefinitionStore, never()).findRevision(any(), any(), any());
  }

  @Test
  void startWorkflow_workflowFound_returnsNewExecutionId() {
    // Given
    final String sessionId = "sess-start";
    final String workflowId = "wf-start";
    final WorkflowDefinition definition =
        Fixtures.workflow(workflowId, "test workflow", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);

    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);

    // Then
    StepVerifier.create(result)
        .assertNext(executionId -> {
          assertThat(executionId).isNotNull();
          // Verify it's a valid UUID format
          try {
            UUID.fromString(executionId);
          } catch (final IllegalArgumentException e) {
            throw new AssertionError("Not a valid UUID: " + executionId, e);
          }
        })
        .verifyComplete();

    // once to load the definition, once to check it is still current before caching
    verify(workflowDefinitionStore, times(2)).find(sessionId, workflowId);
    verify(preparedWorkflowCache).put(eq(sessionId), eq(workflowId), any(), any());
    verify(orchestrator).prepareWorkflow(definition);
    verify(orchestrator)
        .execute(eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any());
  }

  @Test
  void startWorkflow_withPayload_forwardsPayloadToOrchestrator() {
    final String sessionId = "sess-payload";
    final String workflowId = "wf-payload";
    final Map<String, Object> payload = Map.of("message", "hello");
    final WorkflowDefinition definition =
        Fixtures.workflow(workflowId, "test workflow", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);

    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), eq(payload), any()))
        .thenReturn(Mono.empty());

    StepVerifier.create(gateway.startWorkflow(sessionId, workflowId, payload, null))
        .expectNextCount(1)
        .verifyComplete();

    verify(orchestrator)
        .execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), eq(payload), any());
  }

  @Test
  void cancelRunningExecutions_cancelsRunsThatAreStillGoing() {
    final WorkflowDefinition definition =
        Fixtures.workflow("wf-live", "test workflow", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);
    final java.util.concurrent.atomic.AtomicBoolean cancelled =
        new java.util.concurrent.atomic.AtomicBoolean();
    when(workflowDefinitionStore.find("sess-live", "wf-live")).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq("sess-live"), eq("wf-live"), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq("sess-live"), eq("wf-live"), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenReturn(Mono.<Void>never().doOnCancel(() -> cancelled.set(true)));

    StepVerifier.create(gateway.startWorkflow("sess-live", "wf-live", Map.of(), null))
        .expectNextCount(1)
        .verifyComplete();
    assertThat(cancelled).isFalse();

    gateway.cancelRunningExecutions();

    assertThat(cancelled).isTrue();
  }

  @Test
  void killLocally_endsTheRunWithoutAskingAnySupervisor_andIgnoresAnUnknownRun() {
    final ExecutionControl control = mock(ExecutionControl.class);
    final java.util.concurrent.atomic.AtomicBoolean stopRequested =
        new java.util.concurrent.atomic.AtomicBoolean();
    final reactor.core.publisher.Sinks.One<Void> safeStop = reactor.core.publisher.Sinks.one();
    when(control.stopRequested()).thenReturn(stopRequested);
    when(control.safeStopSink()).thenReturn(safeStop);
    when(executionControlStore.findByExecutionId("e-kill")).thenReturn(Optional.of(control));
    org.mockito.Mockito.doCallRealMethod().when(control).kill();
    org.mockito.Mockito.doCallRealMethod().when(control).requestStop();
    when(executionControlStore.findByExecutionId("gone")).thenReturn(Optional.empty());

    gateway.killLocally("gone", "leader lease lost");
    gateway.killLocally("e-kill", "leader lease lost");

    assertThat(stopRequested).isTrue();
    StepVerifier.create(safeStop.asMono()).verifyComplete();
    verify(executionControlStore).remove("e-kill");
    verify(executionControlStore, never()).remove("gone");
  }

  @Test
  void startWorkflow_whileTheWorkflowIsBeingDeleted_isRefused() {
    when(preparedWorkflowCache.isDeleting("s-del", "w-del")).thenReturn(true);

    StepVerifier.create(gateway.startWorkflow("s-del", "w-del", Map.of(), null))
        .expectError(com.infenia.yukta.service.ConflictException.class)
        .verify();
  }

  @Test
  void startWorkflow_workflowNotFound_throwsIllegalArgumentException() {
    // Given
    final String sessionId = "sess-not-found";
    final String workflowId = "wf-not-found";
    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);

    // Then
    StepVerifier.create(result)
        .expectErrorMatches(err ->
            err instanceof IllegalArgumentException
                && err.getMessage().contains("Workflow not found for session")
                && err.getMessage().contains(sessionId)
                && err.getMessage().contains(workflowId))
        .verify();

    verify(workflowDefinitionStore).find(sessionId, workflowId);
  }

  @Test
  void startWorkflow_preparedWorkflowCached_usesCachedVersion() {
    // Given
    final String sessionId = "sess-cached";
    final String workflowId = "wf-cached";
    final WorkflowDefinition definition =
        Fixtures.workflow(workflowId, "cached workflow", List.of(), List.of());
    final PreparedWorkflow cachedPreparedWorkflow = mock(PreparedWorkflow.class);

    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.of(cachedPreparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId),
            eq(workflowId),
            anyString(),
            eq(cachedPreparedWorkflow),
            anyMap(),
            any()))
        .thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);

    // Then
    StepVerifier.create(result)
        .assertNext(executionId -> assertThat(executionId).isNotNull())
        .verifyComplete();

    // Verify prepareWorkflow was NOT called since we used cache
    verify(orchestrator, times(0)).prepareWorkflow(any());
    // Verify execute was still called with cached workflow
    verify(orchestrator)
        .execute(
            eq(sessionId),
            eq(workflowId),
            anyString(),
            eq(cachedPreparedWorkflow),
            anyMap(),
            any());
  }

  @Test
  void startWorkflow_preparedWorkflowNotCached_preparesAndCaches() {
    // Given
    final String sessionId = "sess-prepare";
    final String workflowId = "wf-prepare";
    final WorkflowDefinition definition =
        Fixtures.workflow(workflowId, "workflow to prepare", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);

    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);

    // Then
    StepVerifier.create(result)
        .assertNext(executionId -> assertThat(executionId).isNotNull())
        .verifyComplete();

    // Verify prepareWorkflow was called
    verify(orchestrator).prepareWorkflow(definition);
    // Verify cache.put was called with the prepared workflow
    final ArgumentCaptor<PreparedWorkflow> cacheCaptor =
        ArgumentCaptor.forClass(PreparedWorkflow.class);
    verify(preparedWorkflowCache).put(eq(sessionId), eq(workflowId), cacheCaptor.capture(), any());
    assertThat(cacheCaptor.getValue()).isEqualTo(preparedWorkflow);
  }

  @Test
  void startWorkflow_orchestratorPrepareFailure_propagatesError() {
    // Given
    final String sessionId = "sess-prepare-fail";
    final String workflowId = "wf-prepare-fail";
    final WorkflowDefinition definition =
        Fixtures.workflow(workflowId, "workflow", List.of(), List.of());
    final RuntimeException testError = new RuntimeException("Prepare failed");

    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.error(testError));

    // When
    final Mono<String> result = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void startWorkflow_orchestratorExecuteFailure_returnsExecutionIdAndRunsAsync() {
    // Given - orchestrator execute errors are now handled asynchronously
    final String sessionId = "sess-exec-fail";
    final String workflowId = "wf-exec-fail";
    final WorkflowDefinition definition =
        Fixtures.workflow(workflowId, "workflow", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);
    final RuntimeException testError = new RuntimeException("Execute failed");

    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenReturn(Mono.error(testError));

    // When - execution starts asynchronously, so we get execution ID immediately
    final Mono<String> result = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);

    // Then - returns execution ID without waiting for execution to complete
    StepVerifier.create(result).expectNextMatches(id -> !id.isEmpty()).verifyComplete();
  }

  @Test
  void startWorkflow_workflowDefinitionStoreError_propagatesError() {
    // Given
    final String sessionId = "sess-store-error";
    final String workflowId = "wf-store-error";
    final RuntimeException testError = new RuntimeException("Store error");

    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.error(testError));

    // When
    final Mono<String> result = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);

    // Then
    StepVerifier.create(result).expectError(RuntimeException.class).verify();
  }

  @Test
  void startWorkflow_executionIdUnique_generatesNewIdEachTime() {
    // Given
    final String sessionId = "sess-unique";
    final String workflowId = "wf-unique";
    final WorkflowDefinition definition =
        Fixtures.workflow(workflowId, "workflow", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);

    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenReturn(Mono.empty());

    // When - call twice
    final Mono<String> result1 = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);
    final Mono<String> result2 = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);

    // Then - execution IDs should be different
    final String execId1 = result1.block();
    final String execId2 = result2.block();

    assertThat(execId1).isNotEqualTo(execId2);
    assertThat(execId1).isNotNull();
    assertThat(execId2).isNotNull();
  }

  @Test
  void startWorkflow_executePassesCorrectParameters() {
    // Given
    final String sessionId = "sess-params";
    final String workflowId = "wf-params";
    final WorkflowDefinition definition =
        Fixtures.workflow(workflowId, "workflow", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);

    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.of(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenReturn(Mono.empty());

    // When
    final Mono<String> result = gateway.startWorkflow(sessionId, workflowId, Map.of(), null);

    // Then
    StepVerifier.create(result)
        .assertNext(executionId -> assertThat(executionId).isNotNull())
        .verifyComplete();

    final ArgumentCaptor<String> sessionCaptor = ArgumentCaptor.forClass(String.class);
    final ArgumentCaptor<String> workflowCaptor = ArgumentCaptor.forClass(String.class);
    final ArgumentCaptor<String> executionIdCaptor = ArgumentCaptor.forClass(String.class);
    final ArgumentCaptor<PreparedWorkflow> preparedCaptor =
        ArgumentCaptor.forClass(PreparedWorkflow.class);
    final ArgumentCaptor<Map> contextMapCaptor = ArgumentCaptor.forClass(Map.class);

    verify(orchestrator)
        .execute(
            sessionCaptor.capture(),
            workflowCaptor.capture(),
            executionIdCaptor.capture(),
            preparedCaptor.capture(),
            contextMapCaptor.capture(),
            any());

    assertThat(sessionCaptor.getValue()).isEqualTo(sessionId);
    assertThat(workflowCaptor.getValue()).isEqualTo(workflowId);
    assertThat(contextMapCaptor.getValue()).isEmpty();
  }

  @Test
  void startWorkflow_multipleWorkflows_cachesEachSeparately() {
    // Given
    final String sessionId = "sess-multi";
    final String workflowId1 = "wf-1";
    final String workflowId2 = "wf-2";
    final WorkflowDefinition definition1 =
        Fixtures.workflow(workflowId1, "workflow 1", List.of(), List.of());
    final WorkflowDefinition definition2 =
        Fixtures.workflow(workflowId2, "workflow 2", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow1 = mock(PreparedWorkflow.class);
    final PreparedWorkflow preparedWorkflow2 = mock(PreparedWorkflow.class);

    when(workflowDefinitionStore.find(sessionId, workflowId1)).thenReturn(Mono.just(definition1));
    when(workflowDefinitionStore.find(sessionId, workflowId2)).thenReturn(Mono.just(definition2));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId1), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId2), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition1)).thenReturn(Mono.just(preparedWorkflow1));
    when(orchestrator.prepareWorkflow(definition2)).thenReturn(Mono.just(preparedWorkflow2));
    when(orchestrator.execute(eq(sessionId), anyString(), anyString(), any(), anyMap(), any()))
        .thenReturn(Mono.empty());

    // When
    final Mono<String> result1 = gateway.startWorkflow(sessionId, workflowId1, Map.of(), null);
    final Mono<String> result2 = gateway.startWorkflow(sessionId, workflowId2, Map.of(), null);

    // Then
    final String execId1 = result1.block();
    final String execId2 = result2.block();

    assertThat(execId1).isNotNull();
    assertThat(execId2).isNotNull();
    assertThat(execId1).isNotEqualTo(execId2);

    // Verify both workflows were cached separately
    verify(preparedWorkflowCache).put(eq(sessionId), eq(workflowId1), eq(preparedWorkflow1), any());
    verify(preparedWorkflowCache).put(eq(sessionId), eq(workflowId2), eq(preparedWorkflow2), any());
  }

  @Test
  void restartWorkflow_ofFinishedArchivedExecution_isAccepted() {
    archive.put(
        new com.infenia.yukta.service.archive.ArchivedExecution(
            "finished", "s", "w", mock(PreparedWorkflow.class), "v", Map.of()));
    when(controlBusService.emit(any()))
        .thenAnswer(inv -> {
          final Message<?> message = inv.getArgument(0);
          final var command =
              (com.infenia.yukta.plugin.control.ExecutionControlCommand.RestartCommand)
                  message.payload();
          gateway.completeRestartSuccess(command.newExecutionId());
          return Mono.empty();
        });

    StepVerifier.create(gateway.restartWorkflow("finished")).expectNextCount(1).verifyComplete();
  }

  @Test
  void restartWorkflow_ofAnExecutionThatIsNeitherLiveNorArchived_isRejected() {
    when(executionControlStore.findByExecutionId("gone")).thenReturn(Optional.empty());

    StepVerifier.create(gateway.restartWorkflow("gone"))
        .expectErrorMatches(e -> e.getMessage().contains("Execution not found: gone"))
        .verify();
  }

  private void stubStart(final String sessionId, final String workflowId) {
    final WorkflowDefinition definition =
        Fixtures.workflow(workflowId, "test workflow", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);
    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenReturn(Mono.empty());
  }

  @Test
  void startWorkflow_withTheSameIdempotencyKey_startsOnceAndReturnsTheFirstExecution() {
    stubStart("sess-idem", "wf-idem");

    final String first = gateway.startWorkflow("sess-idem", "wf-idem", Map.of(), "key-1").block();
    final String second = gateway.startWorkflow("sess-idem", "wf-idem", Map.of(), "key-1").block();
    final String other = gateway.startWorkflow("sess-idem", "wf-idem", Map.of(), "key-2").block();

    assertThat(second).isEqualTo(first);
    assertThat(other).isNotEqualTo(first);
    verify(orchestrator, times(2))
        .execute(eq("sess-idem"), eq("wf-idem"), anyString(), any(), anyMap(), any());
  }

  @Test
  void startWorkflow_twoStartsRacingForTheLastSlot_theLoserIsRefusedAndNeverRuns() {
    final WorkflowDefinition definition = Fixtures.workflow("wf-race", "d", List.of(), List.of());
    final PreparedWorkflow prepared = mock(PreparedWorkflow.class);
    when(workflowDefinitionStore.find("s", "wf-race")).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq("s"), eq("wf-race"), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    // Both starts pass the early check and wait on the same preparation before asking for a slot.
    final reactor.core.publisher.Sinks.One<PreparedWorkflow> preparing =
        reactor.core.publisher.Sinks.one();
    when(orchestrator.prepareWorkflow(definition)).thenReturn(preparing.asMono());
    when(orchestrator.execute(eq("s"), eq("wf-race"), anyString(), eq(prepared), anyMap(), any()))
        .thenReturn(Mono.never());
    final DefaultControlBusGateway one =
        new DefaultControlBusGateway(
            controlBusService,
            taskTracker,
            executionControlStore,
            archive,
            orchestrator,
            workflowDefinitionStore,
            preparedWorkflowCache,
            ExecutionSchedulerFixture.create(
                1, 0, 0, OnLimit.REJECT, java.time.Duration.ofSeconds(30)),
            StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
            new com.infenia.yukta.service.log.InMemoryExecutionLogStore());

    final var first = one.startWorkflow("s", "wf-race", Map.of(), null).toFuture();
    final var second = one.startWorkflow("s", "wf-race", Map.of(), null).toFuture();
    preparing.tryEmitValue(prepared);

    assertThat(first.isDone() && second.isDone()).isTrue();
    assertThat(first.isCompletedExceptionally() ^ second.isCompletedExceptionally()).isTrue();
    verify(orchestrator, times(1))
        .execute(eq("s"), eq("wf-race"), anyString(), eq(prepared), anyMap(), any());
  }

  @Test
  void startWorkflow_whenTheServerIsAtItsLimit_isRefusedBeforeAnExecutionIsCreated() {
    final WorkflowDefinition definition = Fixtures.workflow("wf-full", "d", List.of(), List.of());
    when(workflowDefinitionStore.find("s", "wf-full")).thenReturn(Mono.just(definition));
    final var scheduler =
        ExecutionSchedulerFixture.create(1, 0, 0, OnLimit.REJECT, java.time.Duration.ofSeconds(30));
    scheduler.acquire("s", "wf-full", 0, null).permit().block();
    final DefaultControlBusGateway full =
        new DefaultControlBusGateway(
            controlBusService,
            taskTracker,
            executionControlStore,
            archive,
            orchestrator,
            workflowDefinitionStore,
            preparedWorkflowCache,
            scheduler,
            StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
            new com.infenia.yukta.service.log.InMemoryExecutionLogStore());

    StepVerifier.create(full.startWorkflow("s", "wf-full", Map.of(), null))
        .expectError(ExecutionRejectedException.class)
        .verify();

    verify(orchestrator, never()).prepareWorkflow(any());
  }

  @Test
  void startWorkflow_concurrentStartsOfAnUnpreparedWorkflow_prepareItOnce() {
    final WorkflowDefinition definition = Fixtures.workflow("wf-shared", "d", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);
    final java.util.concurrent.atomic.AtomicInteger prepares =
        new java.util.concurrent.atomic.AtomicInteger();
    when(workflowDefinitionStore.find("s", "wf-shared")).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq("s"), eq("wf-shared"), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition))
        .thenReturn(
            Mono.defer(() -> {
              prepares.incrementAndGet();
              return Mono.just(preparedWorkflow).delayElement(java.time.Duration.ofMillis(200));
            }));
    when(orchestrator.execute(any(), any(), anyString(), any(), anyMap(), any()))
        .thenReturn(Mono.empty());

    StepVerifier.create(
            Flux.merge(
                    gateway.startWorkflow("s", "wf-shared", Map.of(), null),
                    gateway.startWorkflow("s", "wf-shared", Map.of(), null),
                    gateway.startWorkflow("s", "wf-shared", Map.of(), null))
                .collectList())
        .assertNext(ids -> assertThat(ids).hasSize(3).doesNotHaveDuplicates())
        .verifyComplete();

    assertThat(prepares).hasValue(1);
  }

  // --- Breakpoint, retry, limits, priority ---

  private WorkflowProgress progressWith(final String nodeId, final RunStatus status) {
    return Fixtures.workflowProgress(
        "e1",
        "s",
        "w",
        RunStatus.FAILED,
        List.of(
            new com.infenia.yukta.model.execution.TaskProgress(
                nodeId, "m", status, null, null, Map.of())),
        null,
        null,
        null,
        null);
  }

  @Test
  void setBreakpoint_emitsCommand_andClearEmitsEmptyOne() {
    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.nodePauseValves()).thenReturn(Map.of("n1", new ReactiveControlValve()));
    when(executionControlStore.findByExecutionId("e1")).thenReturn(Optional.of(control));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    StepVerifier.create(gateway.addBreakpoint("e1", "n1", "payload.x", "1")).verifyComplete();
    StepVerifier.create(gateway.clearBreakpoint("e1", "n1")).verifyComplete();

    final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
    verify(controlBusService, times(2)).emit(captor.capture());
    assertThat(captor.getAllValues().get(0).payload())
        .isEqualTo(
            new com.infenia.yukta.plugin.control.ExecutionControlCommand.SetBreakpointCommand(
                "e1", "n1", "payload.x", "1"));
    assertThat(captor.getAllValues().get(1).payload())
        .isEqualTo(
            new com.infenia.yukta.plugin.control.ExecutionControlCommand.SetBreakpointCommand(
                "e1", "n1", null, null));
  }

  @Test
  void retryNode_ofFailedNode_restartsFromIt() {
    when(taskTracker.getProgressByExecutionId("e1"))
        .thenReturn(progressWith("n1", RunStatus.FAILED));
    when(executionControlStore.findByExecutionId("e1"))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    StepVerifier.create(gateway.retryNode("e1", "n1"))
        .then(() -> {
          final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
          verify(controlBusService).emit(captor.capture());
          final RestartFromNodeCommand cmd = (RestartFromNodeCommand) captor.getValue().payload();
          assertThat(cmd.fromNodeId()).isEqualTo("n1");
          gateway.completeRestartSuccess(cmd.newExecutionId());
        })
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void retryNode_ofTimedOutNode_restartsFromIt() {
    when(taskTracker.getProgressByExecutionId("e1"))
        .thenReturn(progressWith("n1", RunStatus.TIMED_OUT));
    when(executionControlStore.findByExecutionId("e1"))
        .thenReturn(Optional.of(mock(ExecutionControl.class)));
    when(controlBusService.emit(any())).thenReturn(Mono.empty());

    StepVerifier.create(gateway.retryNode("e1", "n1"))
        .then(() -> {
          final ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
          verify(controlBusService).emit(captor.capture());
          final RestartFromNodeCommand cmd = (RestartFromNodeCommand) captor.getValue().payload();
          assertThat(cmd.fromNodeId()).isEqualTo("n1");
          gateway.completeRestartSuccess(cmd.newExecutionId());
        })
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void retryNode_ofNodeThatDidNotFail_unknownNodeOrExecution_isRefused() {
    when(taskTracker.getProgressByExecutionId("e1"))
        .thenReturn(progressWith("n1", RunStatus.SUCCEEDED));
    when(taskTracker.getProgressByExecutionId("nope")).thenReturn(null);

    StepVerifier.create(gateway.retryNode("e1", "n1"))
        .expectErrorMatches(
            e -> e instanceof IllegalArgumentException && e.getMessage().contains("did not fail"))
        .verify();
    StepVerifier.create(gateway.retryNode("e1", "ghost"))
        .expectError(com.infenia.yukta.service.NotFoundException.class)
        .verify();
    StepVerifier.create(gateway.retryNode("nope", "n1"))
        .expectError(com.infenia.yukta.service.NotFoundException.class)
        .verify();
    verify(controlBusService, never()).emit(any());
  }

  @Test
  void limits_reportsTheCurrentSchedulerLimits() {
    final ExecutionScheduler real =
        ExecutionSchedulerFixture.create(3, 1, 7, OnLimit.QUEUE, java.time.Duration.ofSeconds(1));
    final DefaultControlBusGateway limited =
        new DefaultControlBusGateway(
            controlBusService,
            taskTracker,
            executionControlStore,
            archive,
            orchestrator,
            workflowDefinitionStore,
            preparedWorkflowCache,
            real,
            StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
            new com.infenia.yukta.service.log.InMemoryExecutionLogStore());

    StepVerifier.create(limited.limits())
        .assertNext(limits -> {
          assertThat(limits.maxConcurrent()).isEqualTo(3);
          assertThat(limits.maxPerWorkflow()).isEqualTo(1);
          assertThat(limits.queueCapacity()).isEqualTo(7);
          assertThat(limits.running()).isZero();
        })
        .verifyComplete();
  }

  private DefaultControlBusGateway gatewayWith(final ExecutionScheduler scheduler) {
    return new DefaultControlBusGateway(
        controlBusService,
        taskTracker,
        executionControlStore,
        archive,
        orchestrator,
        workflowDefinitionStore,
        preparedWorkflowCache,
        scheduler,
        StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
        new com.infenia.yukta.service.log.InMemoryExecutionLogStore());
  }

  @Test
  void setLimits_negativeValuesAreRefusedNotTakenForUnlimited() {
    final ExecutionScheduler real =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, java.time.Duration.ofSeconds(1));

    StepVerifier.create(gatewayWith(real).changeLimits(-1, 0))
        .expectErrorMessage("Limits cannot be negative; use 0 for no limit")
        .verify();
    StepVerifier.create(gatewayWith(real).changeLimits(0, -3))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void startWorkflow_whenTheOrchestratorThrowsBeforeTheRun_theSlotIsGivenBack() {
    final String sessionId = "sess-throw";
    final String workflowId = "wf-throw";
    final WorkflowDefinition definition = Fixtures.workflow(workflowId, "d", List.of(), List.of());
    final PreparedWorkflow preparedWorkflow = mock(PreparedWorkflow.class);
    final ExecutionScheduler real =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, java.time.Duration.ofSeconds(1));
    when(workflowDefinitionStore.find(sessionId, workflowId)).thenReturn(Mono.just(definition));
    when(preparedWorkflowCache.get(eq(sessionId), eq(workflowId), any(WorkflowDefinition.class)))
        .thenReturn(Optional.empty());
    when(orchestrator.prepareWorkflow(definition)).thenReturn(Mono.just(preparedWorkflow));
    when(orchestrator.execute(
            eq(sessionId), eq(workflowId), anyString(), eq(preparedWorkflow), anyMap(), any()))
        .thenThrow(new IllegalArgumentException("invalid arguments"));

    StepVerifier.create(gatewayWith(real).startWorkflow(sessionId, workflowId, Map.of(), null))
        .expectErrorMessage("invalid arguments")
        .verify();

    assertThat(real.running()).isZero();
  }

  @Test
  void setLimits_changesTheSchedulerLimits_andIsAudited() {
    final com.infenia.yukta.service.log.InMemoryExecutionLogStore auditLog =
        new com.infenia.yukta.service.log.InMemoryExecutionLogStore();
    final ExecutionScheduler real =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, java.time.Duration.ofSeconds(1));
    final DefaultControlBusGateway limited =
        new DefaultControlBusGateway(
            controlBusService,
            taskTracker,
            executionControlStore,
            archive,
            orchestrator,
            workflowDefinitionStore,
            preparedWorkflowCache,
            real,
            StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
            auditLog);
    final List<com.infenia.yukta.security.AuditRecord> sunk = new ArrayList<>();
    limited.setAuditSink(sunk::add);
    real.acquire("s", "w", 0, null).permit().block();
    final var waiting = real.acquire("s", "w", 0, null).permit().toFuture();

    StepVerifier.create(limited.changeLimits(2, 0)).verifyComplete();

    assertThat(sunk)
        .singleElement()
        .satisfies(r -> assertThat(r.command()).isEqualTo("SetLimits(2, 0)"));

    assertThat(waiting).isCompleted();
    assertThat(auditLog.readAll().collectList().block())
        .hasSize(2)
        .allSatisfy(e ->
            assertThat(e.executionId())
                .isEqualTo(com.infenia.yukta.service.log.ExecutionLogEvent.SCHEDULER));
    assertThat(auditLog.readAll().collectList().block().get(0).nodeStatuses())
        .containsEntry("maxConcurrent", "2")
        .containsEntry("maxPerWorkflow", "0");
    assertThat(auditLog.readAll().collectList().block().get(1).status())
        .isEqualTo("SetLimits(2, 0)");
  }

  @Test
  void rawNodeCommand_passesOtherMapPayloads() {
    final Message<?> command = DefaultMessage.create(null, Map.of("action", "ping"));
    final Message<?> response = DefaultMessage.create(null, "pong");
    liveRun("s1", "wf", "run-1");
    when(controlBusService.sendCommand("wf", "run-1", "node", command))
        .thenReturn(Mono.just(response));

    StepVerifier.create(gateway.sendCommand("s1", "wf", null, "node", command))
        .expectNext(response)
        .verifyComplete();
  }

  @Test
  void rawNodeCommand_isAuditedWithTheActor() {
    final com.infenia.yukta.service.log.InMemoryExecutionLogStore auditLog =
        new com.infenia.yukta.service.log.InMemoryExecutionLogStore();
    final DefaultControlBusGateway audited = gatewayWith(auditLog);
    final Message<?> command = DefaultMessage.create(null, Map.of("action", "RESET"));
    liveRun("s1", "wf", "run-1");
    when(controlBusService.sendCommand("wf", "run-1", "node", command))
        .thenReturn(Mono.just(DefaultMessage.create(null, "ok")));

    StepVerifier.create(
            audited
                .sendCommand("s1", "wf", null, "node", command)
                .contextWrite(ctx ->
                    ctx.put(com.infenia.yukta.plugin.control.ControlActor.CONTEXT_KEY, "key:bob")))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(auditLog.readAll().collectList().block())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.type())
              .isEqualTo(com.infenia.yukta.service.log.ExecutionLogEvent.Type.CONTROL_APPLIED);
          assertThat(e.status()).contains("node.signal").contains("key:bob");
        });
  }

  @Test
  void rawNodeCommand_refusedByTheReviewerNeverReachesThePlugin() {
    final com.infenia.yukta.service.log.InMemoryExecutionLogStore auditLog =
        new com.infenia.yukta.service.log.InMemoryExecutionLogStore();
    final DefaultControlBusGateway audited = gatewayWith(auditLog);
    final com.infenia.yukta.service.review.ControlReviewer reviewer =
        mock(com.infenia.yukta.service.review.ControlReviewer.class);
    when(reviewer.review(any()))
        .thenReturn(
            Mono.error(new com.infenia.yukta.service.review.ControlRejectedException("no")));
    audited.setReviewer(reviewer);
    liveRun("s1", "wf", "run-1");

    StepVerifier.create(
            audited.sendCommand(
                "s1", "wf", null, "node", DefaultMessage.create(null, Map.of("action", "RESET"))))
        .expectError(com.infenia.yukta.service.review.ControlRejectedException.class)
        .verify();

    verify(controlBusService, never()).sendCommand(any(), any(), any(), any());
    assertThat(auditLog.readAll().collectList().block())
        .singleElement()
        .satisfies(e ->
            assertThat(e.type())
                .isEqualTo(com.infenia.yukta.service.log.ExecutionLogEvent.Type.CONTROL_REJECTED));
  }

  private DefaultControlBusGateway gatewayWith(
      final com.infenia.yukta.service.log.InMemoryExecutionLogStore auditLog) {
    return new DefaultControlBusGateway(
        controlBusService,
        taskTracker,
        executionControlStore,
        archive,
        orchestrator,
        workflowDefinitionStore,
        preparedWorkflowCache,
        ExecutionSchedulerFixture.create(0, 0, 100, OnLimit.QUEUE, java.time.Duration.ofSeconds(30)),
        StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
        auditLog);
  }

  @Test
  void rawNodeCommand_refusesInputAnswers() {
    final Message<?> signal =
        DefaultMessage.create(
            null, Map.of("executionId", "e", "name", "ok", "decision", "approve"));

    StepVerifier.create(gateway.sendCommand("s1", "wf", null, "node", signal))
        .expectError(com.infenia.yukta.service.review.ControlRejectedException.class)
        .verify();
    StepVerifier.create(
            gateway.sendCommand(
                "s1", "wf", null, "node", DefaultMessage.create(null, Map.of("decision", "x"))))
        .expectError(com.infenia.yukta.service.review.ControlRejectedException.class)
        .verify();
    StepVerifier.create(
            gateway.sendCommand(
                "s1", "wf", null, "node", DefaultMessage.create(null, Map.of("executionId", "e"))))
        .expectError(com.infenia.yukta.service.review.ControlRejectedException.class)
        .verify();
    verify(controlBusService, never()).sendCommand(any(), any(), any(), any());
  }

  @Test
  void setLimits_isRefusedWhenReviewerSaysNo_andTheRefusalIsAudited() {
    final com.infenia.yukta.service.log.InMemoryExecutionLogStore auditLog =
        new com.infenia.yukta.service.log.InMemoryExecutionLogStore();
    final ExecutionScheduler real =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, java.time.Duration.ofSeconds(1));
    final DefaultControlBusGateway limited =
        new DefaultControlBusGateway(
            controlBusService,
            taskTracker,
            executionControlStore,
            archive,
            orchestrator,
            workflowDefinitionStore,
            preparedWorkflowCache,
            real,
            StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
            auditLog);
    final com.infenia.yukta.service.review.ControlReviewer reviewer =
        mock(com.infenia.yukta.service.review.ControlReviewer.class);
    when(reviewer.review(any()))
        .thenReturn(
            Mono.error(new com.infenia.yukta.service.review.ControlRejectedException("no")));
    limited.setReviewer(reviewer);

    StepVerifier.create(
            limited
                .changeLimits(5, 0)
                .contextWrite(ctx ->
                    ctx.put(com.infenia.yukta.plugin.control.ControlActor.CONTEXT_KEY, "key:bob")))
        .expectError(com.infenia.yukta.service.review.ControlRejectedException.class)
        .verify();

    assertThat(auditLog.readAll().collectList().block())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.type())
              .isEqualTo(com.infenia.yukta.service.log.ExecutionLogEvent.Type.CONTROL_REJECTED);
          assertThat(e.status()).isEqualTo("SetLimits(5, 0) [by key:bob]: no");
        });
  }

  @Test
  void setPriority_isAuditedWhetherItWorkedOrNot() {
    final ExecutionScheduler real =
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, java.time.Duration.ofSeconds(1));
    final com.infenia.yukta.service.log.InMemoryExecutionLogStore log =
        new com.infenia.yukta.service.log.InMemoryExecutionLogStore();
    final DefaultControlBusGateway limited =
        new DefaultControlBusGateway(
            controlBusService,
            taskTracker,
            executionControlStore,
            archive,
            orchestrator,
            workflowDefinitionStore,
            preparedWorkflowCache,
            real,
            StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
            log);
    real.acquire("s", "w", 0, null).permit().block();
    real.acquire("s", "w", 0, "waiting").permit().subscribe(_ -> {}, _ -> {});

    StepVerifier.create(limited.changePriority("waiting", 5)).verifyComplete();
    StepVerifier.create(limited.changePriority("running", 5))
        .expectError(IllegalArgumentException.class)
        .verify();

    assertThat(log.readAll().collectList().block())
        .extracting(
            com.infenia.yukta.service.log.ExecutionLogEvent::type,
            com.infenia.yukta.service.log.ExecutionLogEvent::status)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(
                com.infenia.yukta.service.log.ExecutionLogEvent.Type.CONTROL_APPLIED,
                "SetPriority(5)"),
            org.assertj.core.groups.Tuple.tuple(
                com.infenia.yukta.service.log.ExecutionLogEvent.Type.CONTROL_REJECTED,
                "SetPriority(5): Execution running is not waiting for a slot"));
  }

  private DefaultControlBusGateway auditedGateway(
      final com.infenia.yukta.service.log.InMemoryExecutionLogStore auditLog) {
    return new DefaultControlBusGateway(
        controlBusService,
        taskTracker,
        executionControlStore,
        archive,
        orchestrator,
        workflowDefinitionStore,
        preparedWorkflowCache,
        ExecutionSchedulerFixture.create(1, 0, 10, OnLimit.QUEUE, java.time.Duration.ofSeconds(1)),
        StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
        auditLog);
  }

  @Test
  void reviewedAdminAsksAboutTheLiveRunThenActsAndAudits() {
    final com.infenia.yukta.service.log.InMemoryExecutionLogStore auditLog =
        new com.infenia.yukta.service.log.InMemoryExecutionLogStore();
    final DefaultControlBusGateway audited = auditedGateway(auditLog);
    final com.infenia.yukta.service.review.ControlReviewer reviewer =
        mock(com.infenia.yukta.service.review.ControlReviewer.class);
    when(reviewer.review(any())).thenReturn(Mono.empty());
    audited.setReviewer(reviewer);
    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.sessionId()).thenReturn("s");
    when(control.workflowId()).thenReturn("w");
    when(executionControlStore.findByExecutionId("e1")).thenReturn(Optional.of(control));

    StepVerifier.create(
            audited
                .reviewedAdmin(
                    new com.infenia.yukta.plugin.control.ExecutionControlCommand.RecoverCommand(
                        "e1"),
                    "Recover",
                    () -> Mono.just("done"))
                .contextWrite(ctx ->
                    ctx.put(com.infenia.yukta.plugin.control.ControlActor.CONTEXT_KEY, "key:bob")))
        .expectNext("done")
        .verifyComplete();

    verify(reviewer)
        .review(
            org.mockito.ArgumentMatchers.argThat(request ->
                "s".equals(request.sessionId())
                    && "w".equals(request.workflowId())
                    && "key:bob".equals(request.actor())));
    assertThat(auditLog.readAll().collectList().block())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.type())
              .isEqualTo(com.infenia.yukta.service.log.ExecutionLogEvent.Type.CONTROL_APPLIED);
          assertThat(e.status()).isEqualTo("Recover [by key:bob]");
        });
  }

  @Test
  void reviewedAdminWithoutReviewerAuditsFailedAction() {
    final com.infenia.yukta.service.log.InMemoryExecutionLogStore auditLog =
        new com.infenia.yukta.service.log.InMemoryExecutionLogStore();

    StepVerifier.create(
            auditedGateway(auditLog)
                .reviewedAdmin(
                    new com.infenia.yukta.plugin.control.ExecutionControlCommand.DrainCommand(true),
                    "Drain",
                    () -> Mono.<Void>error(new IllegalStateException("busy"))))
        .expectErrorMessage("busy")
        .verify();

    assertThat(auditLog.readAll().collectList().block())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.type())
              .isEqualTo(com.infenia.yukta.service.log.ExecutionLogEvent.Type.CONTROL_REJECTED);
          assertThat(e.status()).isEqualTo("Drain: busy");
        });
  }

  @Test
  void recordAdminAction_isAuditedWithTheActor() {
    final com.infenia.yukta.service.log.InMemoryExecutionLogStore auditLog =
        new com.infenia.yukta.service.log.InMemoryExecutionLogStore();
    final DefaultControlBusGateway audited =
        new DefaultControlBusGateway(
            controlBusService,
            taskTracker,
            executionControlStore,
            archive,
            orchestrator,
            workflowDefinitionStore,
            preparedWorkflowCache,
            ExecutionSchedulerFixture.create(
                1, 0, 10, OnLimit.QUEUE, java.time.Duration.ofSeconds(1)),
            StartIdempotencyFixture.create(java.time.Duration.ofMinutes(1)),
            auditLog);

    StepVerifier.create(
            audited
                .recordAdminAction("DeleteSession(s, force=false)", "s", true, null)
                .contextWrite(ctx ->
                    ctx.put(com.infenia.yukta.plugin.control.ControlActor.CONTEXT_KEY, "key:bob")))
        .verifyComplete();

    assertThat(auditLog.readAll().collectList().block())
        .singleElement()
        .satisfies(
            e -> assertThat(e.status()).isEqualTo("DeleteSession(s, force=false) [by key:bob]"));
  }

  @Test
  void nodeCall_inTheSessionWithoutLiveRun_isNotFound_evenIfAnotherSessionHasOne() {
    when(executionControlStore.findAllActiveByWorkflow("s2", "build")).thenReturn(List.of());

    StepVerifier.create(
            gateway.sendCommand("s2", "build", null, "n", DefaultMessage.create(null, "x")))
        .expectError(com.infenia.yukta.service.NotFoundException.class)
        .verify();
    verify(controlBusService, never()).sendCommand(any(), any(), any(), any());
  }

  @Test
  void nodeCall_withTwoLiveRuns_needsTheExecutionId() {
    final ExecutionControl a = mock(ExecutionControl.class);
    final ExecutionControl b = mock(ExecutionControl.class);
    when(a.executionId()).thenReturn("run-a");
    when(b.executionId()).thenReturn("run-b");
    when(executionControlStore.findAllActiveByWorkflow("s1", "build")).thenReturn(List.of(a, b));
    final Message<?> command = DefaultMessage.create(null, "x");
    when(controlBusService.sendCommand("build", "run-b", "n", command))
        .thenReturn(Mono.just(command));

    StepVerifier.create(gateway.sendCommand("s1", "build", null, "n", command))
        .expectError(com.infenia.yukta.service.ConflictException.class)
        .verify();
    StepVerifier.create(gateway.sendCommand("s1", "build", "run-b", "n", command))
        .expectNext(command)
        .verifyComplete();
    StepVerifier.create(gateway.sendCommand("s1", "build", "run-of-another-session", "n", command))
        .expectError(com.infenia.yukta.service.NotFoundException.class)
        .verify();
  }

  /** Makes {@code executionId} the one live run of the workflow in the session. */
  private void liveRun(final String sessionId, final String workflowId, final String executionId) {
    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.executionId()).thenReturn(executionId);
    when(executionControlStore.findAllActiveByWorkflow(sessionId, workflowId))
        .thenReturn(List.of(control));
  }

  @Test
  void startWhoseConcurrencyKeyResolvesToNothing_isRefusedBeforeAnyRunIsStarted() {
    final WorkflowDefinition def =
        new WorkflowDefinition("w", "d", List.of(), List.of(), null, null);
    when(workflowDefinitionStore.find("s", "w")).thenReturn(Mono.just(def));
    final AdmissionKeys keys = mock(AdmissionKeys.class, _ -> Mono.empty());
    when(keys.claim(eq(def), anyMap()))
        .thenReturn(Mono.error(new IllegalArgumentException("no key")));
    gateway.setAdmissionKeys(keys);

    StepVerifier.create(gateway.startWorkflow("s", "w", Map.of(), null))
        .expectError(IllegalArgumentException.class)
        .verify();

    verify(keys).claim(eq(def), anyMap());
  }
}
