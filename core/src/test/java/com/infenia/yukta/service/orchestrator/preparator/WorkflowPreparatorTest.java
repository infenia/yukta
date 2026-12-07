// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator.preparator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.model.workflow.PreparedWorkflow;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.model.workflow.WorkflowDefinition.Edge;
import com.infenia.yukta.model.workflow.WorkflowDefinition.Node;
import com.infenia.yukta.model.workflow.WorkflowEdge;
import com.infenia.yukta.model.workflow.WorkflowNode;
import com.infenia.yukta.model.workflow.WorkflowTemplate;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.Plugin;
import com.infenia.yukta.service.orchestrator.compiler.WorkflowCompiler;
import com.infenia.yukta.service.orchestrator.validator.WorkflowValidator;
import com.infenia.yukta.service.plugin.PluginRegistry;
import com.infenia.yukta.service.workflow.TopologicalSortService;
import com.infenia.yukta.testing.Fixtures;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
@NoArgsConstructor
@SuppressWarnings({
  "PMD.ExcessiveImports",
  "PMD.TooManyStaticImports",
  "PMD.TooManyMethods",
  "PMD.AvoidDuplicateLiterals"
})
@ExpectedErrorLog("ERROR com.infenia.yukta.service.orchestrator.preparator.WorkflowPreparator - ")
class WorkflowPreparatorTest {

  @Mock private PluginRegistry registry;
  @Mock private WorkflowValidator validator;
  @Mock private TopologicalSortService topologicalSortService;
  @Mock private WorkflowCompiler compiler;
  @Mock private Plugin plugin;
  @Mock private WorkflowTemplate template;

  private WorkflowPreparator preparator;

  @BeforeEach
  void setUp() {
    preparator =
        new WorkflowPreparator(
            registry,
            validator,
            topologicalSortService,
            compiler,
            new com.infenia.yukta.service.worker.RemoteNodes(
                new org.springframework.beans.factory.support.StaticListableBeanFactory()
                    .getBeanProvider(com.infenia.yukta.service.worker.RemoteNodeExecutor.class)));
  }

  @Test
  void prepareWorkflow_singleNode_noEdges_returnsPreparedWorkflow() {
    final Node node = Fixtures.node("n1", "plugin-type", Map.of());
    final WorkflowDefinition def = Fixtures.workflow("wf1", "desc", List.of(node), List.of());
    final WorkflowNode workflowNode = new WorkflowNode("n1", "plugin-type", Map.of());

    when(registry.get("plugin-type")).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(NodeConfig.of(Map.of()))).thenReturn(Mono.empty());
    when(plugin.prepare(NodeConfig.of(Map.of()))).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenReturn(List.of(workflowNode));
    when(compiler.compileTemplate(anyList(), anyMap(), anyMap(), anyList())).thenReturn(template);

    StepVerifier.create(preparator.prepareWorkflow(def))
        .assertNext(pw -> {
          assertThat(pw.pluginCache()).containsKey("n1");
          assertThat(pw.pluginCache().get("n1")).isSameAs(plugin);
          assertThat(pw.topologicalOrder()).hasSize(1);
          assertThat(pw.edges()).isEmpty();
          assertThat(pw.template()).isSameAs(template);
          assertThat(pw.durable()).isTrue();
        })
        .verifyComplete();

    verify(plugin).initialize(NodeConfig.of(Map.of()));
    verify(topologicalSortService).computeTopologicalOrder(anyList(), anyMap(), anyMap());
    verify(compiler).compileTemplate(anyList(), anyMap(), anyMap(), anyList());
  }

  @Test
  void prepareWorkflow_nodeWithPlacement_runsOnTheWorkerAfterTheLocalPluginIsInitialised() {
    final com.infenia.yukta.plugin.type.ProcessorPlugin processor =
        org.mockito.Mockito.mock(com.infenia.yukta.plugin.type.ProcessorPlugin.class);
    final Map<String, Object> placed = Map.of("engine", Map.of("placement", Map.of("pool", "gpu")));
    final Node node = Fixtures.node("n1", "HTTP_REQUEST", placed);
    final WorkflowDefinition def = Fixtures.workflow("wf9", "d", List.of(node), List.of());
    final org.springframework.beans.factory.ObjectProvider<
            com.infenia.yukta.service.worker.RemoteNodeExecutor>
        provider = org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
    when(provider.getIfAvailable())
        .thenReturn(
            org.mockito.Mockito.mock(com.infenia.yukta.service.worker.RemoteNodeExecutor.class));
    final WorkflowPreparator remote =
        new WorkflowPreparator(
            registry,
            validator,
            topologicalSortService,
            compiler,
            new com.infenia.yukta.service.worker.RemoteNodes(provider));
    when(registry.get("HTTP_REQUEST")).thenReturn(processor);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(processor.initialize(NodeConfig.of(placed))).thenReturn(Mono.empty());
    when(processor.prepare(NodeConfig.of(placed))).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenReturn(List.of(new WorkflowNode("n1", "HTTP_REQUEST", placed)));
    when(compiler.compileTemplate(anyList(), anyMap(), anyMap(), anyList())).thenReturn(template);

    StepVerifier.create(remote.prepareWorkflow(def))
        .assertNext(pw ->
            assertThat(pw.pluginCache().get("n1"))
                .isInstanceOf(com.infenia.yukta.service.worker.RemoteProcessor.class))
        .verifyComplete();

    verify(processor).initialize(NodeConfig.of(placed));
  }

  @Test
  void prepareWorkflow_workflowThatIsNotDurable_isPreparedSo() {
    final Node node = Fixtures.node("n1", "plugin-type", Map.of());
    final WorkflowDefinition base = Fixtures.workflow("wf1", "desc", List.of(node), List.of());
    final WorkflowDefinition def =
        new WorkflowDefinition(
            base.workflowId(),
            base.description(),
            base.nodes(),
            base.edges(),
            base.supervisors(),
            base.groupColors(),
            null,
            false,
            null);
    when(registry.get("plugin-type")).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(NodeConfig.of(Map.of()))).thenReturn(Mono.empty());
    when(plugin.prepare(NodeConfig.of(Map.of()))).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenReturn(List.of(new WorkflowNode("n1", "plugin-type", Map.of())));
    when(compiler.compileTemplate(anyList(), anyMap(), anyMap(), anyList())).thenReturn(template);

    StepVerifier.create(preparator.prepareWorkflow(def))
        .assertNext(pw -> assertThat(pw.durable()).isFalse())
        .verifyComplete();
  }

  @Test
  void prepareWorkflow_subscribedTwice_doesNotDuplicateEdges() {
    final Node n1 = Fixtures.node("n1", "type-a", Map.of());
    final Node n2 = Fixtures.node("n2", "type-b", Map.of());
    final WorkflowDefinition def =
        Fixtures.workflow(
            "wf3", "twice", List.of(n1, n2), List.of(new Edge("n1", "n2", "default")));
    when(registry.get(any())).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(any())).thenReturn(Mono.empty());
    when(plugin.prepare(any())).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenReturn(List.of(new WorkflowNode("n1", "type-a", Map.of())));
    when(compiler.compileTemplate(anyList(), anyMap(), anyMap(), anyList())).thenReturn(template);

    final Mono<PreparedWorkflow> prepared = preparator.prepareWorkflow(def);
    StepVerifier.create(prepared).expectNextCount(1).verifyComplete();
    StepVerifier.create(prepared)
        .assertNext(pw -> assertThat(pw.adjacencyList().get("n1")).hasSize(1))
        .verifyComplete();
  }

  @Test
  void prepareWorkflow_twoNodes_oneEdge_buildsAdjacencyAndParentsCorrectly() {
    final Node n1 = Fixtures.node("n1", "type-a", Map.of());
    final Node n2 = Fixtures.node("n2", "type-b", Map.of());
    final Edge edge = new Edge("n1", "n2", "default");
    final WorkflowDefinition def =
        Fixtures.workflow("wf2", "two-node flow", List.of(n1, n2), List.of(edge));

    final WorkflowNode wn1 = new WorkflowNode("n1", "type-a", Map.of());
    final WorkflowNode wn2 = new WorkflowNode("n2", "type-b", Map.of());

    when(registry.get("type-a")).thenReturn(plugin);
    when(registry.get("type-b")).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(any())).thenReturn(Mono.empty());
    when(plugin.prepare(any())).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenReturn(List.of(wn1, wn2));
    when(compiler.compileTemplate(anyList(), anyMap(), anyMap(), anyList())).thenReturn(template);

    StepVerifier.create(preparator.prepareWorkflow(def))
        .assertNext(pw -> {
          assertThat(pw.edges()).hasSize(1);
          final WorkflowEdge we = pw.edges().get(0);
          assertThat(we.source()).isEqualTo("n1");
          assertThat(we.target()).isEqualTo("n2");
          assertThat(we.sourcePort()).isEqualTo("default");
          assertThat(pw.adjacencyList().get("n1")).anyMatch(n -> "n2".equals(n.nodeId()));
          assertThat(pw.parentsList().get("n2")).anyMatch(n -> "n1".equals(n.nodeId()));
          assertThat(pw.pluginCache()).hasSize(2);
        })
        .verifyComplete();

    verify(plugin, times(2)).initialize(any());
  }

  @Test
  void prepareWorkflow_pluginNotFoundForNode_failsWithError() {
    final Node node = Fixtures.node("n1", "missing-type", Map.of());
    final WorkflowDefinition def = Fixtures.workflow("wf3", "desc", List.of(node), List.of());

    when(registry.get("missing-type")).thenReturn(null);
    when(validator.validate(def)).thenReturn(Mono.empty());

    StepVerifier.create(preparator.prepareWorkflow(def))
        .expectErrorMatches(e ->
            e instanceof IllegalArgumentException
                && e.getMessage().contains("Plugin not found: missing-type"))
        .verify();

    verify(plugin, never()).initialize(any());
  }

  @Test
  void prepareWorkflow_validationFails_propagatesError() {
    final Node node = Fixtures.node("n1", "plugin-type", Map.of());
    final WorkflowDefinition def = Fixtures.workflow("wf4", "desc", List.of(node), List.of());

    when(registry.get("plugin-type")).thenReturn(plugin);
    when(validator.validate(def))
        .thenReturn(Mono.error(new IllegalArgumentException("validation failed")));

    StepVerifier.create(preparator.prepareWorkflow(def))
        .expectErrorMatches(e ->
            e instanceof IllegalArgumentException && "validation failed".equals(e.getMessage()))
        .verify();

    verify(plugin, never()).initialize(any());
  }

  @Test
  void prepareWorkflow_pluginInitializeFails_errorPropagatedAndSharedPluginNotShutDown() {
    final Node node = Fixtures.node("n1", "plugin-type", Map.of());
    final WorkflowDefinition def = Fixtures.workflow("wf5", "desc", List.of(node), List.of());

    when(registry.get("plugin-type")).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(any())).thenReturn(Mono.error(new RuntimeException("init failed")));

    StepVerifier.create(preparator.prepareWorkflow(def))
        .expectErrorMatches(
            e -> e instanceof RuntimeException && "init failed".equals(e.getMessage()))
        .verify();

    verify(plugin, never()).close();
  }

  @Test
  void prepareWorkflow_oneOfTwoPluginsNotFound_failsWithError() {
    final Node n1 = Fixtures.node("n1", "type-a", Map.of());
    final Node n2 = Fixtures.node("n2", "missing-type", Map.of());
    final WorkflowDefinition def = Fixtures.workflow("wf8", "desc", List.of(n1, n2), List.of());

    when(registry.get("type-a")).thenReturn(plugin);
    when(registry.get("missing-type")).thenReturn(null);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(any())).thenReturn(Mono.empty());
    when(plugin.prepare(any())).thenReturn(Mono.empty());

    StepVerifier.create(preparator.prepareWorkflow(def))
        .expectErrorMatches(e ->
            e instanceof IllegalArgumentException
                && e.getMessage().contains("Plugin not found: missing-type"))
        .verify();
  }

  @Test
  void prepareWorkflow_nodeConfigPassedToInitialize() {
    final Map<String, Object> config = Map.of("key", "value");
    final Node node = Fixtures.node("n1", "plugin-type", config);
    final WorkflowDefinition def = Fixtures.workflow("wf9", "desc", List.of(node), List.of());
    final WorkflowNode workflowNode = new WorkflowNode("n1", "plugin-type", config);

    when(registry.get("plugin-type")).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(NodeConfig.of(config))).thenReturn(Mono.empty());
    when(plugin.prepare(NodeConfig.of(config))).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenReturn(List.of(workflowNode));
    when(compiler.compileTemplate(anyList(), anyMap(), anyMap(), anyList())).thenReturn(template);

    StepVerifier.create(preparator.prepareWorkflow(def))
        .assertNext(pw -> assertThat(pw).isNotNull())
        .verifyComplete();

    verify(plugin).initialize(NodeConfig.of(config));
  }

  @Test
  void prepareWorkflow_topologicalSortThrows_errorPropagatedAndSharedPluginNotShutDown() {
    final Node node = Fixtures.node("n1", "plugin-type", Map.of());
    final WorkflowDefinition def = Fixtures.workflow("wf10", "desc", List.of(node), List.of());

    when(registry.get("plugin-type")).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(any())).thenReturn(Mono.empty());
    when(plugin.prepare(any())).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenThrow(new IllegalArgumentException("cycle detected"));

    StepVerifier.create(preparator.prepareWorkflow(def))
        .expectErrorMatches(
            e -> e instanceof IllegalArgumentException && "cycle detected".equals(e.getMessage()))
        .verify();

    verify(plugin, never()).close();
  }

  @Test
  void prepareWorkflow_preparedWorkflowContainsCompilerTemplate() {
    final Node node = Fixtures.node("n1", "plugin-type", Map.of());
    final WorkflowDefinition def = Fixtures.workflow("wf11", "desc", List.of(node), List.of());
    final WorkflowNode wn = new WorkflowNode("n1", "plugin-type", Map.of());

    when(registry.get("plugin-type")).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(any())).thenReturn(Mono.empty());
    when(plugin.prepare(any())).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenReturn(List.of(wn));
    when(compiler.compileTemplate(anyList(), anyMap(), anyMap(), anyList())).thenReturn(template);

    StepVerifier.create(preparator.prepareWorkflow(def))
        .assertNext(pw -> assertThat(pw.template()).isSameAs(template))
        .verifyComplete();
  }

  @Test
  void prepareWorkflow_sameTypeTwice_initializesWithEachNodesOwnConfig() {
    final Map<String, Object> cfgA = Map.of("mode", "a");
    final Map<String, Object> cfgB = Map.of("mode", "b");
    final WorkflowDefinition def =
        Fixtures.workflow(
            "wf-same",
            "desc",
            List.of(
                Fixtures.node("n1", "plugin-type", cfgA), Fixtures.node("n2", "plugin-type", cfgB)),
            List.of());

    when(registry.get("plugin-type")).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(any())).thenReturn(Mono.empty());
    when(plugin.prepare(any())).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenReturn(List.of());
    when(compiler.compileTemplate(anyList(), anyMap(), anyMap(), anyList())).thenReturn(template);

    StepVerifier.create(preparator.prepareWorkflow(def)).expectNextCount(1).verifyComplete();

    verify(plugin).initialize(NodeConfig.of(cfgA));
    verify(plugin).initialize(NodeConfig.of(cfgB));
    verify(plugin, never()).close();
  }

  @Test
  void prepareWorkflow_multipleEdges_allEdgesMappedCorrectly() {
    final Node n1 = Fixtures.node("n1", "type-a", Map.of());
    final Node n2 = Fixtures.node("n2", "type-b", Map.of());
    final Node n3 = Fixtures.node("n3", "type-c", Map.of());
    final Edge e1 = new Edge("n1", "n2", "port1");
    final Edge e2 = new Edge("n1", "n3", "port2");
    final WorkflowDefinition def =
        Fixtures.workflow("wf12", "multi-edge", List.of(n1, n2, n3), List.of(e1, e2));

    final WorkflowNode wn1 = new WorkflowNode("n1", "type-a", Map.of());
    final WorkflowNode wn2 = new WorkflowNode("n2", "type-b", Map.of());
    final WorkflowNode wn3 = new WorkflowNode("n3", "type-c", Map.of());

    when(registry.get("type-a")).thenReturn(plugin);
    when(registry.get("type-b")).thenReturn(plugin);
    when(registry.get("type-c")).thenReturn(plugin);
    when(validator.validate(def)).thenReturn(Mono.empty());
    when(plugin.initialize(any())).thenReturn(Mono.empty());
    when(plugin.prepare(any())).thenReturn(Mono.empty());
    when(topologicalSortService.computeTopologicalOrder(anyList(), anyMap(), anyMap()))
        .thenReturn(List.of(wn1, wn2, wn3));
    when(compiler.compileTemplate(anyList(), anyMap(), anyMap(), anyList())).thenReturn(template);

    StepVerifier.create(preparator.prepareWorkflow(def))
        .assertNext(pw -> {
          assertThat(pw.edges()).hasSize(2);
          assertThat(pw.adjacencyList().get("n1")).hasSize(2);
          assertThat(pw.parentsList().get("n2")).hasSize(1);
          assertThat(pw.parentsList().get("n3")).hasSize(1);
        })
        .verifyComplete();
  }
}
