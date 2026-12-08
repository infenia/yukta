// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.exception.GlobalExceptionHandler;
import com.infenia.yukta.mapper.WorkflowMapper;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.session.SessionService;
import com.infenia.yukta.service.workflow.WorkflowGraphService;
import com.infenia.yukta.testing.Fixtures;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

/** Tests for the behaviour described by {@link WorkflowDetailsController}. */
@NoArgsConstructor
@SuppressWarnings("PMD.UnitTestShouldIncludeAssert")
class WorkflowDetailsControllerTest {

  /** The session service. */
  private SessionService sessionService;

  /** The control bus. */
  private ControlBusGateway controlBus;

  /** The client. */
  private WebTestClient client;

  /** The description used by the workflows. */
  private static final String DESC = "desc";

  /** The stage name used by the grouped nodes. */
  private static final String LINT = "lint";

  /** A workflow with two nodes and an edge. */
  private static final WorkflowDefinition WITH_NODE =
      Fixtures.workflow(
          "wf2",
          DESC,
          List.of(Fixtures.node("a", "x", null), Fixtures.node("b", "y", null)),
          List.of(new WorkflowDefinition.Edge("a", "b", "default")));

  /** The value. */
  private static final WorkflowDefinition DEF = Fixtures.workflow("wf", DESC, List.of(), List.of());

  @BeforeEach
  void setUp() {
    sessionService = mock(SessionService.class);
    controlBus = mock(ControlBusGateway.class);
    final WorkflowGraphService graph = mock(WorkflowGraphService.class);
    when(graph.computeTopologicalOrder(DEF)).thenReturn(List.of());
    when(graph.computeTopologicalOrder(WITH_NODE)).thenReturn(List.of("a", "b"));
    when(graph.enrichNode(any()))
        .thenAnswer(call -> {
          final WorkflowDefinition.Node node = call.getArgument(0);
          return new WorkflowGraphService.EnrichedNodeMetadata(
              node.nodeId(), node.type(), null, "d", null, List.of("default"));
        });
    client =
        WebTestClient.bindToController(
                new WorkflowDetailsController(
                    sessionService, graph, controlBus, Mappers.getMapper(WorkflowMapper.class)))
            .controllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  void testGraphForKnownAndUnknownWorkflow() {
    when(sessionService.getSessionWorkflow("s1", "wf")).thenReturn(Mono.just(DEF));
    when(sessionService.getSessionWorkflow("s1", "no")).thenReturn(Mono.empty());

    client
        .get()
        .uri("/api/v1/sessions/s1/workflows/wf/graph")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.data.workflowId")
        .isEqualTo("wf");
    client
        .get()
        .uri("/api/v1/sessions/s1/workflows/no/graph")
        .exchange()
        .expectStatus()
        .isNotFound();
  }

  @Test
  void testExecutionsArePagedAndMissingWorkflowIs404() {
    final var now = Instant.now();
    when(sessionService.getSessionWorkflow("s1", "wf")).thenReturn(Mono.just(DEF));
    when(sessionService.getSessionWorkflow("s1", "no")).thenReturn(Mono.empty());
    when(controlBus.getHistory("s1", "wf"))
        .thenReturn(
            Mono.just(
                List.of(
                    Fixtures.summary("e2", "wf", RunStatus.SUCCEEDED, now, null),
                    Fixtures.summary("e1", "wf", RunStatus.SUCCEEDED, now, null))));

    client
        .get()
        .uri("/api/v1/sessions/s1/workflows/wf/executions?limit=1")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.data.nextCursor")
        .isEqualTo("MTplMg")
        .jsonPath("$.data.items[0].executionId")
        .isEqualTo("e2");
    client
        .get()
        .uri("/api/v1/sessions/s1/workflows/no/executions")
        .exchange()
        .expectStatus()
        .isNotFound();
  }

  @Test
  void testGraphEnrichesNodesAndMapsEdges() {
    when(sessionService.getSessionWorkflow("s1", "wf2")).thenReturn(Mono.just(WITH_NODE));

    client
        .get()
        .uri("/api/v1/sessions/s1/workflows/wf2/graph")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.data.nodes.length()")
        .isEqualTo(2)
        .jsonPath("$.data.nodes[1].nodeId")
        .isEqualTo("b")
        .jsonPath("$.data.edges[0].source")
        .isEqualTo("a")
        .jsonPath("$.data.topologicalOrder[1]")
        .isEqualTo("b");
  }

  @Test
  void testGraphCarriesDeclaredGroupsAndTheWorkflowRunBySubWorkflowNode() {
    final WorkflowDefinition staged =
        Fixtures.workflow(
            "wf3",
            DESC,
            List.of(
                Fixtures.node("lint.heal", "SUB_WORKFLOW", Map.of("workflowId", "heal"), LINT),
                Fixtures.node("odd", "SUB_WORKFLOW", Map.of("workflowId", 3), null),
                Fixtures.node("plain", "x", Map.of("workflowId", "heal"))),
            List.of());
    when(sessionService.getSessionWorkflow("s1", "wf3")).thenReturn(Mono.just(staged));

    client
        .get()
        .uri("/api/v1/sessions/s1/workflows/wf3/graph")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.data.nodes[0].group")
        .isEqualTo(LINT)
        .jsonPath("$.data.nodes[0].subWorkflowId")
        .isEqualTo("heal")
        .jsonPath("$.data.nodes[1].group")
        .isEmpty()
        .jsonPath("$.data.nodes[1].subWorkflowId")
        .isEmpty()
        .jsonPath("$.data.nodes[2].subWorkflowId")
        .isEmpty();
  }

  @Test
  void testGraphCarriesNodeAndGroupColors() {
    final WorkflowDefinition colored =
        new WorkflowDefinition(
            "wf4",
            DESC,
            List.of(
                new WorkflowDefinition.Node("a", "x", Map.of(), LINT, "violet"),
                Fixtures.node("b", "x", Map.of())),
            List.of(),
            List.of(),
            Map.of(LINT, "teal"));
    when(sessionService.getSessionWorkflow("s1", "wf4")).thenReturn(Mono.just(colored));

    client
        .get()
        .uri("/api/v1/sessions/s1/workflows/wf4/graph")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.data.nodes[0].color")
        .isEqualTo("violet")
        .jsonPath("$.data.nodes[1].color")
        .isEmpty()
        .jsonPath("$.data.groupColors.lint")
        .isEqualTo("teal");
  }

  @Test
  void testGraphPrefersNodeDescription() {
    final WorkflowDefinition described =
        new WorkflowDefinition(
            "wf5",
            DESC,
            List.of(
                new WorkflowDefinition.Node("a", "x", Map.of(), null, null, "Mine"),
                Fixtures.node("b", "x", Map.of())),
            List.of(),
            List.of(),
            Map.of());
    when(sessionService.getSessionWorkflow("s1", "wf5")).thenReturn(Mono.just(described));

    client
        .get()
        .uri("/api/v1/sessions/s1/workflows/wf5/graph")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.data.nodes[0].description")
        .isEqualTo("Mine");
  }
}
