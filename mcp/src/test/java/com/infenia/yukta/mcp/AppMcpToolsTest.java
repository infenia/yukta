// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.mcp.dto.ControlActionResult;
import com.infenia.yukta.mcp.dto.ControlBusStatus;
import com.infenia.yukta.mcp.dto.ExecutionLogs;
import com.infenia.yukta.mcp.dto.NodeControlAction;
import com.infenia.yukta.mcp.dto.PluginCreationGuide;
import com.infenia.yukta.mcp.dto.PluginDetails;
import com.infenia.yukta.mcp.dto.PluginList;
import com.infenia.yukta.mcp.dto.PluginSummary;
import com.infenia.yukta.mcp.dto.SchedulerLimitsResult;
import com.infenia.yukta.mcp.dto.SessionCreationGuide;
import com.infenia.yukta.mcp.dto.SessionCreationResult;
import com.infenia.yukta.mcp.dto.SessionDetails;
import com.infenia.yukta.mcp.dto.SessionList;
import com.infenia.yukta.mcp.dto.SessionSummary;
import com.infenia.yukta.mcp.dto.WhoamiResult;
import com.infenia.yukta.mcp.dto.WorkflowControlAction;
import com.infenia.yukta.mcp.dto.WorkflowHistory;
import com.infenia.yukta.mcp.dto.WorkflowStartResult;
import com.infenia.yukta.mcp.provider.InputProvider;
import com.infenia.yukta.mcp.provider.LogProvider;
import com.infenia.yukta.mcp.provider.PluginInfoProvider;
import com.infenia.yukta.mcp.provider.ResultProvider;
import com.infenia.yukta.mcp.provider.SessionInfoProvider;
import com.infenia.yukta.mcp.provider.SystemHealthProvider;
import com.infenia.yukta.mcp.provider.WorkflowControlProvider;
import com.infenia.yukta.mcp.provider.WorkflowExecutionProvider;
import com.infenia.yukta.model.execution.WorkflowProgress;
import com.infenia.yukta.model.session.SessionConfigData;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.testing.Fixtures;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class AppMcpToolsTest {

  private AppMcpTools mcpTools;
  private SessionInfoProvider sessionInfoProvider;
  private LogProvider logProvider;
  private WorkflowExecutionProvider workflowExecutionProvider;
  private WorkflowControlProvider workflowControlProvider;
  private PluginInfoProvider pluginInfoProvider;
  private SystemHealthProvider systemHealthProvider;
  private ResultProvider resultProvider;
  private com.infenia.yukta.mcp.provider.WorkflowVersionProvider workflowVersionProvider;
  private com.infenia.yukta.mcp.provider.SupervisorProvider supervisorProvider;

  private com.infenia.yukta.mcp.provider.MetricsProvider metricsProvider;
  private InputProvider inputProvider;
  private com.infenia.yukta.mcp.provider.NotificationProvider notificationProvider;

  private com.infenia.yukta.mcp.provider.DiagnosisProvider diagnosisProvider;

  @BeforeEach
  void setUp() {
    sessionInfoProvider = mock(SessionInfoProvider.class);
    logProvider = mock(LogProvider.class);
    workflowExecutionProvider = mock(WorkflowExecutionProvider.class);
    workflowControlProvider = mock(WorkflowControlProvider.class);
    pluginInfoProvider = mock(PluginInfoProvider.class);
    systemHealthProvider = mock(SystemHealthProvider.class);
    resultProvider = mock(ResultProvider.class);
    workflowVersionProvider = mock(com.infenia.yukta.mcp.provider.WorkflowVersionProvider.class);
    metricsProvider = mock(com.infenia.yukta.mcp.provider.MetricsProvider.class);
    supervisorProvider = mock(com.infenia.yukta.mcp.provider.SupervisorProvider.class);
    inputProvider = mock(InputProvider.class);
    notificationProvider = mock(com.infenia.yukta.mcp.provider.NotificationProvider.class);
    diagnosisProvider = mock(com.infenia.yukta.mcp.provider.DiagnosisProvider.class);
    mcpTools =
        new AppMcpTools(
            sessionInfoProvider,
            logProvider,
            diagnosisProvider,
            workflowExecutionProvider,
            workflowControlProvider,
            pluginInfoProvider,
            systemHealthProvider,
            resultProvider,
            workflowVersionProvider,
            metricsProvider,
            supervisorProvider,
            inputProvider,
            notificationProvider);
  }

  @Test
  void testGetFailureDigestAndSearchLogsDelegateToTheProvider() {
    final var digest =
        new com.infenia.yukta.mcp.dto.FailureDigestResult(
            new com.infenia.yukta.service.diagnosis.FailureDigest(
                "e1", "wf", RunStatus.FAILED, true, 1, List.of(), List.of(), 0, List.of()),
            "n");
    final var search =
        new com.infenia.yukta.mcp.dto.LogSearchResult(
            new com.infenia.yukta.service.diagnosis.RunLogSearch(
                "e1",
                com.infenia.yukta.service.diagnosis.LogSearchMode.COUNT,
                1,
                0,
                0,
                List.of(),
                0,
                List.of(),
                false,
                null,
                null),
            "n");
    when(diagnosisProvider.getFailureDigest("s1", "e1")).thenReturn(Mono.just(digest));
    when(diagnosisProvider.searchLogs("s1", "e1", true, "a", "all", "ERROR", "x", 1, null, 5, null))
        .thenReturn(Mono.just(search));

    StepVerifier.create(mcpTools.getFailureDigest("s1", "e1")).expectNext(digest).verifyComplete();
    StepVerifier.create(
            mcpTools.searchLogs("s1", "e1", true, "a", "all", "ERROR", "x", 1, null, 5, null))
        .expectNext(search)
        .verifyComplete();
  }

  @Test
  void testGetExecutionResultDelegatesToTheProvider() {
    var results =
        new com.infenia.yukta.mcp.dto.ExecutionResultView("e1", false, null, false, 0, null, null);
    when(resultProvider.getExecutionResult("s1", "e1", 3L, null)).thenReturn(Mono.just(results));

    StepVerifier.create(mcpTools.getExecutionResult("s1", "e1", 3L, null))
        .expectNext(results)
        .verifyComplete();
  }

  @Test
  void testGetSessionDetails() {
    var details = new SessionDetails("session-1", List.of("wf-1"));
    when(sessionInfoProvider.getSessionDetails("session-1")).thenReturn(Mono.just(details));

    StepVerifier.create(mcpTools.getSessionDetails("session-1"))
        .expectNext(details)
        .verifyComplete();
  }

  @Test
  void testListSessions() {
    var summaries = List.of(new SessionSummary("s1", 2));
    when(sessionInfoProvider.listSessions(false)).thenReturn(Mono.just(summaries));

    StepVerifier.create(mcpTools.listSessions(null))
        .expectNext(new SessionList(summaries))
        .verifyComplete();
  }

  @Test
  void testGetExecutionLogs() {
    var logs = new ExecutionLogs("e1", 1, 1, List.of("line1"));
    when(logProvider.getExecutionLogs("s1", "e1", null, null, null, "n", "ERROR"))
        .thenReturn(Mono.just(logs));

    StepVerifier.create(mcpTools.getExecutionLogs("s1", "e1", null, null, null, "n", "ERROR"))
        .expectNext(logs)
        .verifyComplete();
  }

  @Test
  void testGetNodeOutput() {
    var result =
        new com.infenia.yukta.mcp.dto.NodeOutputResult(
            "e1",
            new com.infenia.yukta.logging.api.NodeOutputSlice(
                "n1", "all", 0, 0, 0, false, null, List.of()),
            "notice");
    when(logProvider.getNodeOutput("s1", "e1", "n1", "stderr", 5, null, null, null, "x", 2))
        .thenReturn(Mono.just(result));

    StepVerifier.create(
            mcpTools.getNodeOutput("s1", "e1", "n1", "stderr", 5, null, null, null, "x", 2))
        .expectNext(result)
        .verifyComplete();
  }

  @Test
  void testGetWorkflowDetails() {
    var def = mock(WorkflowDefinition.class);
    when(workflowExecutionProvider.getWorkflowDetails("s1", "w1")).thenReturn(Mono.just(def));

    StepVerifier.create(mcpTools.getWorkflowDetails("s1", "w1")).expectNext(def).verifyComplete();
  }

  @Test
  void testStartWorkflow() {
    var result = new WorkflowStartResult("exec-1", null);
    when(workflowExecutionProvider.startWorkflow("s1", "w1", "k1", null, null))
        .thenReturn(Mono.just(result));

    StepVerifier.create(mcpTools.startWorkflow("s1", "w1", "k1", null, null))
        .expectNext(result)
        .verifyComplete();
  }

  @Test
  void testGetWorkflowStatus() {
    final var start = java.time.Instant.parse("2026-01-01T00:00:00Z");
    final var task =
        new com.infenia.yukta.model.execution.TaskProgress(
            "n",
            "ECHO",
            RunStatus.RUNNING,
            start,
            null,
            java.util.Map.of(),
            new com.infenia.yukta.model.execution.TaskProgress.Breakpoint("f", "v"),
            null);
    final var progress =
        new WorkflowProgress(
            "e1",
            "s1",
            "w",
            RunStatus.RUNNING,
            List.of(task),
            start,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    when(workflowExecutionProvider.getWorkflowStatus("s1", "e1", null))
        .thenReturn(Mono.just(progress));

    StepVerifier.create(mcpTools.getWorkflowStatus("s1", "e1", null, null))
        .assertNext(status -> {
          org.assertj.core.api.Assertions.assertThat(status.executionId()).isEqualTo("e1");
          org.assertj.core.api.Assertions.assertThat(status.tasks().getFirst().breakpoint())
              .isEqualTo(new com.infenia.yukta.mcp.dto.ExecutionStatus.Breakpoint("f", "v"));
        })
        .verifyComplete();
  }

  @Test
  void testGetWorkflowStatusCanHideSucceededNodes() {
    final var ok =
        new com.infenia.yukta.model.execution.TaskProgress(
            "ok", "M", com.infenia.yukta.plugin.control.RunStatus.SUCCEEDED, null, null, null);
    final var bad =
        new com.infenia.yukta.model.execution.TaskProgress(
            "bad", "M", com.infenia.yukta.plugin.control.RunStatus.FAILED, null, null, null);
    final var progress =
        new WorkflowProgress(
            "e1",
            "s1",
            "wf",
            com.infenia.yukta.plugin.control.RunStatus.FAILED,
            List.of(ok, bad),
            java.time.Instant.EPOCH,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    when(workflowExecutionProvider.getWorkflowStatus("s1", "e1", 0))
        .thenReturn(Mono.just(progress));

    StepVerifier.create(mcpTools.getWorkflowStatus("s1", "e1", 0, true))
        .assertNext(p ->
            org.assertj.core.api.Assertions.assertThat(p.tasks())
                .extracting(t -> t.nodeId())
                .containsExactly("bad"))
        .verifyComplete();
  }

  @Test
  void testGetWorkflowHistory() {
    final var summary = Fixtures.summary("e1", "wf", RunStatus.RUNNING, null, null);
    when(workflowExecutionProvider.getWorkflowHistory("s1"))
        .thenReturn(Mono.just(List.of(summary)));

    StepVerifier.create(mcpTools.getWorkflowHistory("s1", null, null))
        .expectNext(
            new WorkflowHistory(List.of(com.infenia.yukta.mcp.dto.ExecutionSummary.from(summary))))
        .verifyComplete();
  }

  @Test
  void testControlWorkflow() {
    var result = new ControlActionResult("PAUSE", "e1", null, List.of(), "ok");
    when(workflowControlProvider.controlWorkflow(
            "s1", WorkflowControlAction.PAUSE, "e1", null, null, null, true, null))
        .thenReturn(Mono.just(result));
    when(workflowControlProvider.controlWorkflow(
            "s1", WorkflowControlAction.PAUSE, "e2", null, null, null, false, null))
        .thenReturn(Mono.just(result));

    StepVerifier.create(
            mcpTools.controlWorkflow(
                "s1", WorkflowControlAction.PAUSE, "e1", null, null, null, true, null))
        .expectNext(result)
        .verifyComplete();
    StepVerifier.create(
            mcpTools.controlWorkflow(
                "s1", WorkflowControlAction.PAUSE, "e2", null, null, null, null, null))
        .expectNext(result)
        .verifyComplete();
  }

  @Test
  void testGetExecutionTree() {
    final var run = Fixtures.summary("e1", "wf", RunStatus.RUNNING, null, null);
    when(workflowControlProvider.getExecutionTree("s1", "e1")).thenReturn(Mono.just(List.of(run)));

    StepVerifier.create(mcpTools.getExecutionTree("s1", "e1", null, null))
        .assertNext(history ->
            org.assertj.core.api.Assertions.assertThat(history.executions())
                .containsExactly(com.infenia.yukta.mcp.dto.ExecutionSummary.from(run)))
        .verifyComplete();
  }

  @Test
  void testControlNode() {
    var result = new ControlActionResult("STEP", "e1", "n1", List.of(), "ok");
    when(workflowControlProvider.controlNode("s1", "e1", "n1", NodeControlAction.STEP, null, null))
        .thenReturn(Mono.just(result));

    StepVerifier.create(mcpTools.controlNode("s1", "e1", "n1", NodeControlAction.STEP, null, null))
        .expectNext(result)
        .verifyComplete();
  }

  @Test
  void testSetNodeBreakpoint() {
    var result = new ControlActionResult("BREAKPOINT_SET", "e1", "n1", List.of(), "ok");
    when(workflowControlProvider.addBreakpoint("s1", "e1", "n1", "payload.status", "error"))
        .thenReturn(Mono.just(result));

    StepVerifier.create(mcpTools.addNodeBreakpoint("s1", "e1", "n1", "payload.status", "error"))
        .expectNext(result)
        .verifyComplete();
  }

  @Test
  void testWorkflowVersionToolsDelegateToTheProvider() {
    var versions = new com.infenia.yukta.mcp.dto.WorkflowVersions("s1", "w1", List.of());
    var diff =
        new com.infenia.yukta.service.workflow.store.WorkflowDiff(
            false, List.of("b"), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    var rollback = new com.infenia.yukta.mcp.dto.WorkflowRollback("w1", "0001-a");
    when(workflowVersionProvider.versions("s1", "w1")).thenReturn(Mono.just(versions));
    when(workflowVersionProvider.diff("s1", "w1", "0001-a", null)).thenReturn(Mono.just(diff));
    when(workflowVersionProvider.rollback("s1", "w1", "0001-a")).thenReturn(Mono.just(rollback));

    StepVerifier.create(mcpTools.listWorkflowVersions("s1", "w1"))
        .expectNext(versions)
        .verifyComplete();
    StepVerifier.create(mcpTools.diffWorkflowVersions("s1", "w1", "0001-a", null))
        .expectNext(diff)
        .verifyComplete();
    StepVerifier.create(mcpTools.rollbackWorkflow("s1", "w1", "0001-a"))
        .expectNext(rollback)
        .verifyComplete();
  }

  @Test
  void testListAiBackends() {
    var info = new com.infenia.yukta.plugin.ai.AiBackend.Info("A", "d", List.of());
    when(pluginInfoProvider.listAiBackends()).thenReturn(List.of(info));

    StepVerifier.create(mcpTools.listAiBackends())
        .expectNext(new com.infenia.yukta.mcp.dto.AiBackendList(List.of(info)))
        .verifyComplete();
  }

  @Test
  void testListPlugins() {
    var summary = mock(PluginSummary.class);
    when(pluginInfoProvider.listPlugins()).thenReturn(List.of(summary));

    StepVerifier.create(mcpTools.listPlugins())
        .expectNext(new PluginList(List.of(summary)))
        .verifyComplete();
  }

  @Test
  void testGetPluginDetails() {
    var details = mock(PluginDetails.class);
    when(pluginInfoProvider.getPluginDetails("test", null)).thenReturn(details);

    StepVerifier.create(mcpTools.getPluginDetails("test", null))
        .expectNext(details)
        .verifyComplete();
  }

  @Test
  void testGetControlBusStatus() {
    var status = mock(ControlBusStatus.class);
    when(systemHealthProvider.getControlBusStatus(null)).thenReturn(Mono.just(status));

    StepVerifier.create(mcpTools.getControlBusStatus(null)).expectNext(status).verifyComplete();
  }

  @Test
  void testGetSessionCreationInstructions() {
    var guide = mock(SessionCreationGuide.class);
    when(sessionInfoProvider.getSessionCreationInstructions()).thenReturn(guide);

    StepVerifier.create(mcpTools.getSessionCreationInstructions())
        .expectNext(guide)
        .verifyComplete();
  }

  @Test
  void testCreateSession() {
    var response = new SessionCreationResult("s1", List.of("wf-1"), List.of(), true);
    var config = new SessionConfigData("s1", "n", "d", "i", null, null, null);
    when(sessionInfoProvider.createSession(config, false)).thenReturn(Mono.just(response));

    final var request =
        new com.infenia.yukta.mcp.dto.SessionDefinition(
            "s1", "n", "d", "i", null, null, null, null);
    StepVerifier.create(mcpTools.createSession(request, null))
        .expectNext(response)
        .verifyComplete();
  }

  @Test
  void createSessionRefusesTwoWorkflowsWithOneId() {
    final var workflow =
        new com.infenia.yukta.model.workflow.WorkflowDefinition(
            "w", "d", List.of(), List.of(), null, null);
    final var request =
        new com.infenia.yukta.mcp.dto.SessionDefinition(
            "s1", "n", "d", "i", null, null, List.of(workflow, workflow), null);
    StepVerifier.create(mcpTools.createSession(request, null))
        .verifyErrorMatches(e -> e.getMessage().contains("Two workflows have the workflowId w"));
  }

  @Test
  void testGetPluginCreationGuide() {
    var guide = mock(PluginCreationGuide.class);
    when(pluginInfoProvider.getPluginCreationGuide("all")).thenReturn(guide);

    StepVerifier.create(mcpTools.getPluginCreationGuide("all")).expectNext(guide).verifyComplete();
  }

  @Test
  void testNoteWorkflowVersionDelegatesToTheProvider() {
    var note = new com.infenia.yukta.mcp.dto.WorkflowVersionNote("w1", "0001-a", "why");
    when(workflowVersionProvider.note("s1", "w1", "0001-a", "why")).thenReturn(Mono.just(note));

    StepVerifier.create(mcpTools.noteWorkflowVersion("s1", "w1", "0001-a", "why"))
        .expectNext(note)
        .verifyComplete();
  }

  @Test
  void deleteTools_passForceThroughAndDefaultItToFalse() {
    final ControlActionResult done =
        new ControlActionResult("DELETE_SESSION", null, null, List.of(), "ok");
    when(sessionInfoProvider.deleteSession("s", false)).thenReturn(Mono.just(done));
    when(sessionInfoProvider.deleteWorkflow("s", "w", true)).thenReturn(Mono.just(done));

    StepVerifier.create(mcpTools.deleteSession("s", null)).expectNext(done).verifyComplete();
    StepVerifier.create(mcpTools.deleteWorkflow("s", "w", true)).expectNext(done).verifyComplete();
  }

  @Test
  void whoami_delegatesToTheHealthProvider() {
    final WhoamiResult who =
        new WhoamiResult(
            true,
            "alice",
            "OPERATOR",
            null,
            true,
            java.util.Map.of("startRuns", true),
            null,
            java.util.List.of());
    when(systemHealthProvider.whoami()).thenReturn(Mono.just(who));

    StepVerifier.create(mcpTools.whoami()).expectNext(who).verifyComplete();
  }

  @Test
  void schedulerLimitsTools_delegateToTheControlProvider() {
    final SchedulerLimitsResult limits = new SchedulerLimitsResult(4, 2, 1, 0, 100);
    when(workflowControlProvider.getSchedulerLimits()).thenReturn(Mono.just(limits));
    when(workflowControlProvider.setSchedulerLimits(4, 2)).thenReturn(Mono.just(limits));

    StepVerifier.create(mcpTools.getSchedulerLimits()).expectNext(limits).verifyComplete();
    StepVerifier.create(mcpTools.setSchedulerLimits(4, 2)).expectNext(limits).verifyComplete();
  }

  @Test
  void metricsSnapshotDelegatesToTheMetricsProvider() {
    final var snapshot =
        new com.infenia.yukta.mcp.dto.MetricsSnapshot("session:s1", 0, java.util.Map.of("a", 1.0));
    when(metricsProvider.getMetricsSnapshot("session:s1")).thenReturn(Mono.just(snapshot));

    StepVerifier.create(mcpTools.getMetricsSnapshot("session:s1"))
        .expectNext(snapshot)
        .verifyComplete();
  }

  @Test
  void supervisorToolsDelegateToTheSupervisorProvider() {
    final var listing =
        new com.infenia.yukta.mcp.dto.SupervisorListing(
            List.of(), List.of(), List.of(), List.of("t"));
    final var owned = new com.infenia.yukta.mcp.dto.SupervisorAssignmentList("p", List.of());
    final var check = new com.infenia.yukta.mcp.dto.SupervisorCheck(true, List.of());
    final var deleted = new com.infenia.yukta.mcp.dto.SupervisorDeleted("p", true);
    final var details =
        new com.infenia.yukta.mcp.dto.SupervisorDetails(
            "p", "t", null, false, Map.of(), List.of(), List.of());
    final var supervision = new com.infenia.yukta.mcp.dto.SupervisionAnswer(List.of());
    when(supervisorProvider.list()).thenReturn(Mono.just(listing));
    when(supervisorProvider.setAssignments("p", List.of(), null)).thenReturn(Mono.just(owned));
    when(supervisorProvider.checkAssignments("p", List.of())).thenReturn(Mono.just(check));
    when(supervisorProvider.delete("p")).thenReturn(Mono.just(deleted));
    when(supervisorProvider.details("p")).thenReturn(Mono.just(details));
    when(supervisorProvider.supervision("s", "w", null, null)).thenReturn(Mono.just(supervision));

    StepVerifier.create(mcpTools.listSupervisors()).expectNext(listing).verifyComplete();
    StepVerifier.create(mcpTools.setAssignments("p", List.of(), null))
        .expectNext(owned)
        .verifyComplete();
    StepVerifier.create(mcpTools.checkAssignment("p", List.of()))
        .expectNext(check)
        .verifyComplete();
    StepVerifier.create(mcpTools.deleteSupervisor("p")).expectNext(deleted).verifyComplete();
    StepVerifier.create(mcpTools.getSupervisor("p")).expectNext(details).verifyComplete();
    StepVerifier.create(mcpTools.getSupervision("s", "w", null, null))
        .expectNext(supervision)
        .verifyComplete();
  }

  @Test
  void supervisionSummaryDelegatesToTheSupervisorProvider() {
    final var summary =
        new com.infenia.yukta.mcp.dto.SupervisionSummaryView(
            2,
            List.of(
                new com.infenia.yukta.mcp.dto.SupervisionSummaryView.UnownedWorkflow("s", "w")));
    when(supervisorProvider.summary()).thenReturn(Mono.just(summary));

    StepVerifier.create(mcpTools.getSupervisionSummary()).expectNext(summary).verifyComplete();
  }

  @Test
  void supervisorCatalogToolsDelegateToTheSupervisorProvider() {
    final var types =
        new com.infenia.yukta.mcp.dto.SupervisorTypeList(
            List.of(
                new com.infenia.yukta.mcp.dto.SupervisorTypeList.Entry("t", "T", "RULES", "d")));
    final var details =
        new com.infenia.yukta.mcp.dto.SupervisorTypeDetails(
            "t",
            "T",
            "d",
            "u",
            "RULES",
            List.of(),
            List.of(),
            List.of("*"),
            java.util.Map.of(),
            List.of(),
            false);
    final var saved = new com.infenia.yukta.mcp.dto.SupervisorSaved("s", "t", null, true);
    when(supervisorProvider.types()).thenReturn(types);
    when(supervisorProvider.type("t")).thenReturn(details);
    when(supervisorProvider.save("s", "t", java.util.Map.of("k", 1), true, "why"))
        .thenReturn(Mono.just(saved));

    StepVerifier.create(mcpTools.listSupervisorEngines()).expectNext(types).verifyComplete();
    StepVerifier.create(mcpTools.getSupervisorEngine("t")).expectNext(details).verifyComplete();
    StepVerifier.create(mcpTools.saveSupervisor("s", "t", java.util.Map.of("k", 1), true, "why"))
        .expectNext(saved)
        .verifyComplete();
  }

  @Test
  void supervisorReadAndCredentialToolsDelegateToTheSupervisorProvider() {
    final var contract = new com.infenia.yukta.mcp.dto.SupervisorContractInfo(1, List.of("list"));
    final var ownership =
        new com.infenia.yukta.mcp.dto.SupervisorOwnership(
            "s", "w", true, "sup-run", java.util.Map.of("build", "sup-b"));
    final var presets = new com.infenia.yukta.mcp.dto.SupervisorPresetList("t", List.of());
    final var versions = new com.infenia.yukta.mcp.dto.SupervisorVersionList("sup", List.of());
    final var saved = new com.infenia.yukta.mcp.dto.SupervisorSaved("sup", "t", null, false);
    final var replay = new com.infenia.yukta.mcp.dto.SupervisorReplay("sup", "e", List.of());
    final var credential = new com.infenia.yukta.mcp.dto.SupervisorCredential("sup", "tok", null);
    final var detached = new com.infenia.yukta.mcp.dto.SupervisorDetached("sup", true);
    when(supervisorProvider.contract()).thenReturn(contract);
    when(supervisorProvider.ownership("s", "w")).thenReturn(Mono.just(ownership));
    when(supervisorProvider.presets("t")).thenReturn(Mono.just(presets));
    when(supervisorProvider.versions("sup")).thenReturn(Mono.just(versions));
    when(supervisorProvider.rollback("sup", 2)).thenReturn(Mono.just(saved));
    when(supervisorProvider.replay("sup", "e", java.util.Map.of("k", 1)))
        .thenReturn(Mono.just(replay));
    when(supervisorProvider.issueCredential("sup", 4)).thenReturn(Mono.just(credential));
    when(supervisorProvider.revokeCredential("sup")).thenReturn(Mono.just(detached));

    StepVerifier.create(mcpTools.getSupervisorContract()).expectNext(contract).verifyComplete();
    StepVerifier.create(mcpTools.getOwnership("s", "w")).expectNext(ownership).verifyComplete();
    StepVerifier.create(mcpTools.listSupervisorPresets("t")).expectNext(presets).verifyComplete();
    StepVerifier.create(mcpTools.listSupervisorVersions("sup"))
        .expectNext(versions)
        .verifyComplete();
    StepVerifier.create(mcpTools.rollbackSupervisor("sup", 2)).expectNext(saved).verifyComplete();
    StepVerifier.create(mcpTools.replaySupervisor("sup", "e", java.util.Map.of("k", 1)))
        .expectNext(replay)
        .verifyComplete();
    StepVerifier.create(mcpTools.createCredential("sup", 4))
        .expectNext(credential)
        .verifyComplete();
    StepVerifier.create(mcpTools.revokeCredential("sup")).expectNext(detached).verifyComplete();
  }

  @Test
  void testRulesToolsDelegateToTheProvider() {
    final var doc =
        new com.infenia.yukta.mcp.dto.SupervisorRulesDoc("sup", 2, java.util.Map.of("rules", 1));
    final var replay = new com.infenia.yukta.mcp.dto.SupervisorReplay("sup", "e", List.of());
    when(supervisorProvider.rules("sup")).thenReturn(Mono.just(doc));
    when(supervisorProvider.saveRules("sup", java.util.Map.of("rules", 1)))
        .thenReturn(Mono.just(doc));
    when(supervisorProvider.replayRules("sup", "e", null)).thenReturn(Mono.just(replay));

    StepVerifier.create(mcpTools.getRules("sup")).expectNext(doc).verifyComplete();
    StepVerifier.create(mcpTools.saveRules("sup", java.util.Map.of("rules", 1)))
        .expectNext(doc)
        .verifyComplete();
    StepVerifier.create(mcpTools.replayRules("sup", "e", null)).expectNext(replay).verifyComplete();
  }

  @Test
  void testInputToolsDelegateToTheProvider() {
    final var inputs =
        new com.infenia.yukta.mcp.dto.PendingInputs("s1", List.of("OPEN"), List.of(), false);
    final var done =
        new com.infenia.yukta.mcp.dto.ControlActionResult(
            "ANSWER_INPUT", "e1", "n1", List.of(), "ok");
    when(inputProvider.list("s1", "OPEN")).thenReturn(Mono.just(inputs));
    when(inputProvider.answer("s1", "e1", "r1", "ok", "t", "{}", "why"))
        .thenReturn(Mono.just(done));
    when(inputProvider.escalate("s1", "e1", "r1", "because", "advice")).thenReturn(Mono.just(done));

    StepVerifier.create(mcpTools.listPendingInputs("s1", "OPEN"))
        .expectNext(inputs)
        .verifyComplete();
    StepVerifier.create(mcpTools.answerInput("s1", "e1", "r1", "ok", "t", "{}", "why"))
        .expectNext(done)
        .verifyComplete();
    StepVerifier.create(mcpTools.escalateInput("s1", "e1", "r1", "because", "advice"))
        .expectNext(done)
        .verifyComplete();
  }

  @Test
  void testNotificationToolsDelegateToTheProvider() {
    var list = new com.infenia.yukta.mcp.dto.NotificationList(java.util.List.of(), false);
    var marked = new com.infenia.yukta.mcp.dto.MarkedRead(2);
    when(notificationProvider.list(true, "ACTION")).thenReturn(Mono.just(list));
    when(notificationProvider.markRead(java.util.List.of("a", "b"), false))
        .thenReturn(Mono.just(marked));
    when(notificationProvider.markRead(null, true)).thenReturn(Mono.just(marked));

    StepVerifier.create(mcpTools.listNotifications(true, "ACTION"))
        .expectNext(list)
        .verifyComplete();
    StepVerifier.create(mcpTools.markNotificationsRead(java.util.List.of("a", "b"), null))
        .expectNext(marked)
        .verifyComplete();
    StepVerifier.create(mcpTools.markNotificationsRead(null, true))
        .expectNext(marked)
        .verifyComplete();
  }
}
