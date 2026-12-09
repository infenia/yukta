// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.infenia.yukta.model.execution.RunControlState;
import com.infenia.yukta.model.workflow.WorkflowDefinition.Edge;
import com.infenia.yukta.model.workflow.WorkflowDefinition.Node;
import com.infenia.yukta.plugin.control.ControlActor;
import com.infenia.yukta.plugin.control.StopMode;
import com.infenia.yukta.plugin.control.Supervisor;
import com.infenia.yukta.plugin.control.SupervisorAttachment;
import com.infenia.yukta.plugin.control.SupervisorScope;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.log.ExecutionLogEvent;
import com.infenia.yukta.service.log.ExecutionLogStore;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import com.infenia.yukta.service.supervisor.SupervisorService;
import com.infenia.yukta.service.workflow.store.WorkflowDefinitionStore;
import com.infenia.yukta.testing.Fixtures;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import reactor.util.context.Context;
import tools.jackson.databind.json.JsonMapper;

/**
 * Attaches the rule supervisor to the real control bus: a rule reacts to a running node by pausing
 * the workflow, and another rule refuses to kill it.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = "yukta.process.allow-any=true")
@NoArgsConstructor
class SupervisorAcceptanceTest {

  private static final Duration WAIT = Duration.ofSeconds(30);

  private static final String RULES_JSON =
      """
      {"operatorAccess":["*"],"rules":[
        {"id":"pause-when-running",
         "when":{"event":"NodeStatusChanged","status":"RUNNING","module":"PROCESS_EXECUTOR"},
         "then":{"command":"PauseWorkflow"}},
        {"id":"no-kill",
         "deny":{"command":"StopWorkflow","if":"mode == 'KILL'","reason":"use DRAIN or CANCEL"}}
      ]}
      """;

  @Autowired private ControlBusGateway gateway;
  @Autowired private WorkflowDefinitionStore definitions;
  @Autowired private TaskTrackerService tracker;
  @Autowired private ExecutionLogStore executionLog;

  @Autowired private SupervisorService supervisors;

  /** Gives the session a supervisor with the rules. */
  private void supervise(final String session) {
    supervisors
        .saveSupervisor(
            new Supervisor(
                session,
                "rules",
                JsonMapper.builder().build().readValue(RULES_JSON, Map.class),
                false))
        .then(
            supervisors.attach(
                new SupervisorAttachment(
                    session, session, new SupervisorScope.Session(session), true)))
        .block(WAIT);
  }

  @Test
  @com.infenia.yukta.testsupport.ExpectedErrorLog(
      "ERROR com.infenia.yukta.service.control.gateway.DefaultControlBusGateway - Failed to stop")
  void rule_pausesRunningWorkflow() {
    final String session = "sup-" + UUID.randomUUID();
    supervise(session);
    final String workflowId = "wf-" + UUID.randomUUID();
    final Node step =
        Fixtures.node(
            "p",
            "PROCESS_EXECUTOR",
            Map.of("command", List.of("sleep", "60"), "outputFormat", "RAW"));
    definitions
        .save(
            session,
            Fixtures.workflow(
                workflowId,
                "supervised",
                List.of(
                    Fixtures.node("t", "CONSTANT_SOURCE", Map.of()),
                    step,
                    Fixtures.node("end", "CONSOLE_TERMINAL", Map.of())),
                List.of(new Edge("t", "p", null), new Edge("p", "end", null))))
        .block();

    final String executionId = gateway.startWorkflow(session, workflowId, Map.of(), null).block();

    // the rule pauses the run once the node is running
    await()
        .atMost(WAIT)
        .until(() ->
            RunControlState.PAUSED == tracker.getProgressByExecutionId(executionId).controlState());
    assertThat(tracker.getProgressByExecutionId(executionId).controlState())
        .isEqualTo(RunControlState.PAUSED);
    // the control log entry is written after the state flips, so wait for it too
    await()
        .atMost(WAIT)
        .untilAsserted(() ->
            assertThat(executionLog.readAll().collectList().block())
                .filteredOn(event -> event.executionId().equals(executionId))
                .anySatisfy(event -> {
                  assertThat(event.type()).isEqualTo(ExecutionLogEvent.Type.CONTROL_APPLIED);
                  assertThat(event.status()).isEqualTo("run.pause [by " + session + "]");
                }));

    assertThatThrownBy(() ->
            gateway
                .stopWorkflow(session, workflowId, "cleanup", StopMode.KILL)
                .contextWrite(
                    Context.of(ControlActor.CHANNEL_KEY, ControlActor.Channel.OPERATOR.name()))
                .block(WAIT))
        .hasMessageContaining("use DRAIN or CANCEL");
    gateway.stopWorkflow(session, workflowId, "cleanup", StopMode.CANCEL).block(WAIT);
  }
}
