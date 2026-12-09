// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator.strategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.message.channel.DirectNodeMessageChannel;
import com.infenia.yukta.message.channel.NodeMessageChannel;
import com.infenia.yukta.message.channel.NodeMessageChannelProvider;
import com.infenia.yukta.model.workflow.ParentEdgeInfo;
import com.infenia.yukta.model.workflow.WorkflowNode;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.plugin.core.Plugin;
import com.infenia.yukta.plugin.store.SecretProvider;
import com.infenia.yukta.plugin.type.ProcessorPlugin;
import com.infenia.yukta.plugin.type.TerminalPlugin;
import com.infenia.yukta.plugin.type.TriggerPlugin;
import com.infenia.yukta.plugin.util.VariableResolver;
import com.infenia.yukta.service.orchestrator.ResultCollector;
import com.infenia.yukta.service.orchestrator.assembly.AssemblyContext;
import com.infenia.yukta.service.orchestrator.assembly.NodeAssembler;
import com.infenia.yukta.service.orchestrator.stream.NodeStreams;
import com.infenia.yukta.service.orchestrator.stream.StreamTopologyDecorator;
import com.infenia.yukta.service.orchestrator.stream.UpstreamFailure;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import com.infenia.yukta.service.result.ExecutionResultService;
import com.infenia.yukta.service.result.ResultEvent;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.store.ActivePluginRegistry;
import com.infenia.yukta.service.runtime.valve.ReactiveControlValve;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NoArgsConstructor
@SuppressWarnings({
  "PMD.CouplingBetweenObjects",
  "PMD.ExcessiveImports",
  "PMD.TooManyStaticImports",
  "PMD.TooManyMethods",
  "PMD.AvoidDuplicateLiterals",
  "PMD.UseShortArrayInitializer",
  "PMD.UseVarargs"
})
class TerminalNodeAssemblerStrategyTest {

  @Mock private TaskTrackerService tracker;
  @Mock private StreamTopologyDecorator streamTopologyDecorator;
  @Mock private NodeMessageChannelProvider channelProvider;
  @Mock private ActivePluginRegistry activePluginRegistry;

  private final ExecutionResultService resultService =
      new ExecutionResultService(100, Duration.ofMinutes(5), 10);

  private TerminalNodeAssemblerStrategy strategy;

  private static final String NODE_ID = "terminal-node-1";
  private static final String EXECUTION_ID = "exec-001";
  private static final String SESSION_ID = "session-001";
  private static final String WORKFLOW_ID = "wf-001";

  @BeforeEach
  void setUp() {
    when(channelProvider.channelFor(any(), any())).thenReturn(new DirectNodeMessageChannel());
    strategy =
        new TerminalNodeAssemblerStrategy(
            tracker,
            Schedulers.boundedElastic(),
            streamTopologyDecorator,
            channelProvider,
            activePluginRegistry,
            new VariableResolver(mock(SecretProvider.class)),
            resultService);
  }

  // ── supports() ────────────────────────────────────────────────────────────

  @Test
  void supports_terminalPlugin_returnsTrue() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    assertThat(strategy.supports(terminal, false)).isTrue();
  }

  @Test
  void supports_terminalPluginWithParents_returnsTrue() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    assertThat(strategy.supports(terminal, true)).isTrue();
  }

  @Test
  void supports_triggerPlugin_returnsFalse() {
    final TriggerPlugin trigger = mock(TriggerPlugin.class);
    assertThat(strategy.supports(trigger, false)).isFalse();
  }

  @Test
  void supports_processorPlugin_returnsFalse() {
    final ProcessorPlugin processor = mock(ProcessorPlugin.class);
    assertThat(strategy.supports(processor, false)).isFalse();
  }

  @Test
  void supports_genericWorkflowPlugin_returnsFalse() {
    final Plugin plugin = mock(Plugin.class);
    assertThat(strategy.supports(plugin, false)).isFalse();
  }

  // ── createAssembler() ─────────────────────────────────────────────────────

  @Test
  void createAssembler_returnsNonNullAssembler() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());

    final NodeAssembler assembler =
        strategy.createAssembler(
            node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0]);

    assertThat(assembler).isNotNull();
  }

  @Test
  void createAssembler_assembleAddsTerminalMonoToContext() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "data");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.empty());
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Flux<Message<?>> parentStream = Flux.just(msg);
    final AssemblyContext context = buildContext(parentStream);

    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(parentStream);

    final NodeAssembler assembler =
        strategy.createAssembler(
            node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0]);
    assembler.assemble(context);

    assertThat(context.terminals()).hasSize(1);
    verify(tracker).recordPluginStart(context.executionId());
  }

  @Test
  void createAssembler_terminalCompletion_emitsRunningAndSuccessTrackerEvents() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "data");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.empty());
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.just(msg));

    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    final NodeAssembler assembler =
        strategy.createAssembler(
            node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0]);
    assembler.assemble(context);

    StepVerifier.create(context.terminals().getFirst()).verifyComplete();

    verify(tracker, atLeastOnce())
        .emitTaskStatusEvent(
            eq(EXECUTION_ID), eq(NODE_ID), anyString(), any(RunStatus.class), any());
    verify(activePluginRegistry).register(WORKFLOW_ID, EXECUTION_ID, NODE_ID, terminal);
    verify(activePluginRegistry).unregister(WORKFLOW_ID, EXECUTION_ID, NODE_ID);
  }

  @Test
  void createAssembler_terminalReached_reportsReachedAndCompletionMetadata() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "data");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> inv.<Flux<Message<?>>>getArgument(0).then());
    when(terminal.completionMetadata(any())).thenReturn(Map.of("outcome", "RETRY"));
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.just(msg));
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);
    StepVerifier.create(context.terminals().getFirst()).verifyComplete();

    verify(tracker)
        .emitTaskStatusEvent(
            eq(EXECUTION_ID),
            eq(NODE_ID),
            anyString(),
            eq(RunStatus.SUCCEEDED),
            eq(Map.of("reached", true, "outcome", "RETRY")));
  }

  @Test
  void createAssembler_terminalSubscribedWithoutInput_isNotRunning() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.empty());
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.empty());
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.empty());

    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);
    StepVerifier.create(context.terminals().getFirst()).verifyComplete();

    verify(tracker, never())
        .emitTaskStatusEvent(
            eq(EXECUTION_ID), eq(NODE_ID), anyString(), eq(RunStatus.RUNNING), any());
  }

  @Test
  void createAssembler_terminalFirstInput_emitsRunning() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "data");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> inv.<Flux<Message<?>>>getArgument(0).then());
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.just(msg));
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);
    StepVerifier.create(context.terminals().getFirst()).verifyComplete();

    // RUNNING at the first activity, then once more carrying what the node started with
    verify(tracker, times(2))
        .emitTaskStatusEvent(
            eq(EXECUTION_ID), eq(NODE_ID), anyString(), eq(RunStatus.RUNNING), any());
    verify(tracker)
        .emitTaskStatusEvent(
            eq(EXECUTION_ID),
            eq(NODE_ID),
            anyString(),
            eq(RunStatus.RUNNING),
            eq(Map.of("input", "data")));
  }

  @Test
  void createAssembler_terminalNotReached_isSkippedWithoutCompletionMetadata() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.empty());
    when(terminal.completionMetadata(any())).thenReturn(Map.of("outcome", "RETRY"));
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.empty());
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.empty());

    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);
    StepVerifier.create(context.terminals().getFirst()).verifyComplete();

    verify(tracker)
        .emitTaskStatusEvent(
            eq(EXECUTION_ID),
            eq(NODE_ID),
            anyString(),
            eq(RunStatus.SKIPPED),
            eq(Map.of("reached", false)));
  }

  @Test
  @SuppressWarnings("unchecked")
  void createAssembler_terminalInput_isPublishedAsResultsWithNodeEnd() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "final-answer");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(invocation -> ((Flux<Message<?>>) invocation.getArgument(0)).then());
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.just(msg));
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);
    StepVerifier.create(context.terminals().getFirst()).verifyComplete();
    resultService.complete(EXECUTION_ID, RunStatus.SUCCEEDED);

    StepVerifier.create(resultService.stream(EXECUTION_ID))
        .assertNext(event -> {
          assertThat(event.nodeId()).isEqualTo(NODE_ID);
          assertThat(event.payload()).isEqualTo("final-answer");
        })
        .assertNext(event -> assertThat(event.status()).isEqualTo(RunStatus.SUCCEEDED))
        .assertNext(event -> assertThat(event.kind().name()).isEqualTo("EXECUTION_END"))
        .verifyComplete();
  }

  @Test
  void createAssembler_terminalError_emitsFailureTrackerEvent() {
    final RuntimeException error = new RuntimeException("terminal failure");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.error(error));
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "data");
    final AssemblyContext context = buildContext(Flux.just(msg));

    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    final NodeAssembler assembler =
        strategy.createAssembler(
            node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0]);
    assembler.assemble(context);

    StepVerifier.create(context.terminals().getFirst()).verifyError(RuntimeException.class);

    // the reason travels with the status, so a watcher need not read the logs
    verify(tracker, atLeastOnce())
        .emitTaskStatusEvent(
            eq(EXECUTION_ID),
            eq(NODE_ID),
            anyString(),
            eq(RunStatus.FAILED),
            argThat(metadata -> metadata.containsKey(NodeStreams.ERROR_KEY)));
    verify(activePluginRegistry).register(WORKFLOW_ID, EXECUTION_ID, NODE_ID, terminal);
    verify(activePluginRegistry).unregister(WORKFLOW_ID, EXECUTION_ID, NODE_ID);
  }

  @Test
  void createAssembler_errorFromUpstream_emitsUpstreamFailed() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenAnswer(inv -> ((Flux<?>) inv.getArgument(0)).then());
    when(terminal.isBlocking()).thenReturn(false);
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Flux<Message<?>> failing = Flux.error(new IllegalStateException("upstream broke"));
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(failing);
    final AssemblyContext context = buildContext(failing);

    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    StepVerifier.create(context.terminals().getFirst()).verifyError(UpstreamFailure.class);
    verify(tracker, atLeastOnce())
        .emitTaskStatusEvent(
            eq(EXECUTION_ID), eq(NODE_ID), anyString(), eq(RunStatus.UPSTREAM_FAILED), any());
  }

  @Test
  void createAssembler_stalledAfterFirstInput_timesOut() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> {
          final Flux<Message<?>> input = inv.getArgument(0);
          return input.then();
        });
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Message<?> first = DefaultMessage.create(UUID.randomUUID(), "data");
    final Flux<Message<?>> stalled = Flux.concat(Flux.just(first), Flux.never());
    final AssemblyContext context = buildContext(stalled);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(stalled);

    strategy
        .createAssembler(node, terminal, Duration.ofMillis(100), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    StepVerifier.create(context.terminals().getFirst())
        .verifyError(java.util.concurrent.TimeoutException.class);
  }

  @Test
  void createAssembler_hangsAfterItsLastInput_timesOut() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> {
          final Flux<Message<?>> input = inv.getArgument(0);
          // takes all its input, then never finishes (a flush that hangs)
          return input.then(Mono.never());
        });
    when(terminal.isBlocking()).thenReturn(false);
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Flux<Message<?>> one = Flux.just(DefaultMessage.create(UUID.randomUUID(), "data"));
    final AssemblyContext context = buildContext(one);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(one);

    strategy
        .createAssembler(node, terminal, Duration.ofMillis(100), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    StepVerifier.create(context.terminals().getFirst())
        .verifyError(java.util.concurrent.TimeoutException.class);
  }

  @Test
  void createAssembler_cancelledTerminal_reportsCancelled() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> {
          final Flux<Message<?>> input = inv.getArgument(0);
          return input.then();
        });
    when(terminal.isBlocking()).thenReturn(false);
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Flux<Message<?>> waiting = Flux.never();
    final AssemblyContext context = buildContext(waiting);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(waiting);
    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    StepVerifier.create(context.terminals().getFirst()).expectSubscription().thenCancel().verify();

    verify(tracker)
        .emitTaskStatusEvent(
            eq(EXECUTION_ID), eq(NODE_ID), anyString(), eq(RunStatus.CANCELLED), any());
  }

  @Test
  void createAssembler_stalledAfterFirstInput_reportsTimedOut() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> {
          final Flux<Message<?>> input = inv.getArgument(0);
          return input.then();
        });
    when(terminal.isBlocking()).thenReturn(false);
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Message<?> first = DefaultMessage.create(UUID.randomUUID(), "data");
    final Flux<Message<?>> stalled = Flux.concat(Flux.just(first), Flux.never());
    final AssemblyContext context = buildContext(stalled);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(stalled);
    strategy
        .createAssembler(node, terminal, Duration.ofMillis(100), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    StepVerifier.create(context.terminals().getFirst())
        .verifyError(java.util.concurrent.TimeoutException.class);

    verify(tracker)
        .emitTaskStatusEvent(
            eq(EXECUTION_ID), eq(NODE_ID), anyString(), eq(RunStatus.TIMED_OUT), any());
  }

  @Test
  void createAssembler_noInputYet_doesNotTimeOut() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> {
          final Flux<Message<?>> input = inv.getArgument(0);
          return input.then();
        });
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Flux<Message<?>> waiting = Flux.never();
    final AssemblyContext context = buildContext(waiting);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(waiting);

    strategy
        .createAssembler(node, terminal, Duration.ofMillis(100), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    // The upstream has produced nothing yet, so this node's idle clock has not started.
    StepVerifier.create(context.terminals().getFirst())
        .expectSubscription()
        .expectNoEvent(Duration.ofMillis(500))
        .thenCancel()
        .verify();
  }

  @Test
  void createAssembler_blockingTerminal_subscribesOnScheduler() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "data");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.empty());
    when(terminal.isBlocking()).thenReturn(true);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.just(msg));

    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    final NodeAssembler assembler =
        strategy.createAssembler(
            node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0]);
    assembler.assemble(context);

    assertThat(context.terminals()).hasSize(1);
    StepVerifier.create(context.terminals().getFirst()).verifyComplete();
  }

  @Test
  void createAssembler_resultCollectorInContext_addsMessagesToCollector() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "result-data");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    final ResultCollector collector = mock(ResultCollector.class);

    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> {
          final Flux<Message<?>> input = inv.getArgument(0);
          return input.then();
        });
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.just(msg));

    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    final NodeAssembler assembler =
        strategy.createAssembler(
            node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0]);
    assembler.assemble(context);

    final Mono<Void> terminalMono =
        context.terminals().getFirst().contextWrite(Context.of("resultCollector", collector));

    StepVerifier.create(terminalMono).verifyComplete();

    verify(collector).add(any());
    verify(collector)
        .addCompletion(eq(NODE_ID), argThat(m -> Boolean.TRUE.equals(m.get("reached"))));
  }

  @Test
  void
      createAssembler_resultCollectorInContext_recordsNoCompletion_whenNothingReachedTheTerminal() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    final ResultCollector collector = mock(ResultCollector.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> {
          final Flux<Message<?>> input = inv.getArgument(0);
          return input.then();
        });
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.empty());
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.empty());

    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    StepVerifier.create(
            context.terminals().getFirst().contextWrite(Context.of("resultCollector", collector)))
        .verifyComplete();
    verify(collector, never()).addCompletion(any(), any());
  }

  @Test
  void createAssembler_noResultCollectorInContext_completesNormally() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "data");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> {
          final Flux<Message<?>> input = inv.getArgument(0);
          return input.then();
        });
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.just(msg));

    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    final NodeAssembler assembler =
        strategy.createAssembler(
            node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0]);
    assembler.assemble(context);

    StepVerifier.create(context.terminals().getFirst()).verifyComplete();
  }

  @Test
  void createAssembler_multipleParentEdges_mergesStreams() {
    final Message<?> msg1 = DefaultMessage.create(UUID.randomUUID(), "a");
    final Message<?> msg2 = DefaultMessage.create(UUID.randomUUID(), "b");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.empty());
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final ParentEdgeInfo[] parentEdges = {
      new ParentEdgeInfo(0, "source-1", null), new ParentEdgeInfo(1, "source-2", null)
    };
    @SuppressWarnings("unchecked")
    final Flux<Message<?>>[] streams = new Flux[] {Flux.just(msg1), Flux.just(msg2), null};
    final AssemblyContext context = buildContextWithStreams(streams);

    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg1, msg2));

    final NodeAssembler assembler =
        strategy.createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, parentEdges);
    assembler.assemble(context);

    verify(streamTopologyDecorator).mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class));
    assertThat(context.terminals()).hasSize(1);
  }

  @Test
  void createAssembler_multipleAssembles_eachAddsOwnTerminalMono() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "data");
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.empty());
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node1 = new WorkflowNode("t1", "terminal", Map.of());
    final WorkflowNode node2 = new WorkflowNode("t2", "terminal", Map.of());

    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    @SuppressWarnings("unchecked")
    final Flux<Message<?>>[] streams = new Flux[2];
    final AssemblyContext context = buildContextWithStreams(streams);

    final NodeAssembler a1 =
        strategy.createAssembler(
            node1, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0]);
    final NodeAssembler a2 =
        strategy.createAssembler(
            node2, terminal, Duration.ofSeconds(5), 1, 1024, new ParentEdgeInfo[0]);

    a1.assemble(context);
    a2.assemble(context);

    assertThat(context.terminals()).hasSize(2);
  }

  @Test
  void createAssembler_callsInboundChannel() {
    final Message<?> msg = DefaultMessage.create(UUID.randomUUID(), "input");
    final NodeMessageChannel channel = mock(NodeMessageChannel.class);
    when(channelProvider.channelFor(eq(NODE_ID), any())).thenReturn(channel);
    when(channel.inbound(eq(NODE_ID), eq(EXECUTION_ID), any())).thenAnswer(i -> i.getArgument(2));

    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.empty());
    when(terminal.isBlocking()).thenReturn(false);

    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.just(msg));

    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.just(msg));

    final NodeAssembler assembler =
        strategy.createAssembler(
            node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0]);
    assembler.assemble(context);

    verify(channelProvider).channelFor(eq(NODE_ID), any());
    verify(channel).inbound(eq(NODE_ID), eq(EXECUTION_ID), any());
    verify(channel, never()).outbound(any(), any(), any());
  }

  // ── mutation baseline (#1124) ─────────────────────────────────────────────

  private List<RunStatus> nodeEndStatuses(final RunStatus runStatus) {
    resultService.complete(EXECUTION_ID, runStatus);
    return resultService.stream(EXECUTION_ID)
        .filter(event -> NODE_ID.equals(event.nodeId()) && event.status() != null)
        .map(ResultEvent::status)
        .collectList()
        .block();
  }

  @Test
  void createAssembler_terminalNotReached_reportsSkippedNodeEnd() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.empty());
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final AssemblyContext context = buildContext(Flux.empty());
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(Flux.empty());

    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);
    StepVerifier.create(context.terminals().getFirst()).verifyComplete();

    assertThat(nodeEndStatuses(RunStatus.SUCCEEDED)).containsExactly(RunStatus.SKIPPED);
  }

  @Test
  void createAssembler_terminalError_reportsFailureNodeEnd() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any())).thenReturn(Mono.error(new RuntimeException("boom")));
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Flux<Message<?>> one = Flux.just(DefaultMessage.create(UUID.randomUUID(), "data"));
    final AssemblyContext context = buildContext(one);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(one);

    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);
    StepVerifier.create(context.terminals().getFirst()).verifyError(RuntimeException.class);

    assertThat(nodeEndStatuses(RunStatus.FAILED)).contains(RunStatus.FAILED);
  }

  @Test
  void createAssembler_cancelledTerminal_reportsCancelledNodeEnd() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> ((Flux<Message<?>>) inv.getArgument(0)).then());
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Flux<Message<?>> waiting = Flux.never();
    final AssemblyContext context = buildContext(waiting);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(waiting);
    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    StepVerifier.create(context.terminals().getFirst()).expectSubscription().thenCancel().verify();

    assertThat(nodeEndStatuses(RunStatus.CANCELLED)).contains(RunStatus.CANCELLED);
  }

  @Test
  void createAssembler_pausedAfterFirstInput_doesNotTimeOut() {
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv -> ((Flux<Message<?>>) inv.getArgument(0)).then());
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Sinks.Many<Message<?>> source = Sinks.many().unicast().onBackpressureBuffer();
    final Flux<Message<?>> input = source.asFlux();
    final ReactiveControlValve valve = new ReactiveControlValve();
    final AssemblyContext context = buildContext(input, valve);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(input);
    strategy
        .createAssembler(node, terminal, Duration.ofMillis(100), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    StepVerifier.create(context.terminals().getFirst())
        .expectSubscription()
        .then(() -> source.tryEmitNext(DefaultMessage.create(UUID.randomUUID(), "data")))
        .then(valve::pause)
        .expectNoEvent(Duration.ofMillis(500))
        .thenCancel()
        .verify();
  }

  @Test
  void createAssembler_pausedAfterItsLastInput_doesNotTimeOut() {
    final ReactiveControlValve valve = new ReactiveControlValve();
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv ->
            ((Flux<Message<?>>) inv.getArgument(0))
                .then(Mono.fromRunnable(valve::pause))
                .then(Mono.never()));
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Flux<Message<?>> one = Flux.just(DefaultMessage.create(UUID.randomUUID(), "data"));
    final AssemblyContext context = buildContext(one, valve);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(one);
    strategy
        .createAssembler(node, terminal, Duration.ofMillis(100), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);

    StepVerifier.create(context.terminals().getFirst())
        .expectSubscription()
        .expectNoEvent(Duration.ofMillis(500))
        .thenCancel()
        .verify();
  }

  @Test
  void createAssembler_blockingTerminal_takesInputAndSubscribesOnTheScheduler() {
    assertThat(runThreads(true)).allMatch(name -> name.startsWith("boundedElastic"));
  }

  @Test
  void createAssembler_nonBlockingTerminal_staysOnTheSubscribingThread() {
    assertThat(runThreads(false)).noneMatch(name -> name.startsWith("boundedElastic"));
  }

  /** The threads that the terminal subscribes on and receives its input on. */
  private List<String> runThreads(final boolean blocking) {
    final List<String> threads = new CopyOnWriteArrayList<>();
    final TerminalPlugin terminal = mock(TerminalPlugin.class);
    when(terminal.isBlocking()).thenReturn(blocking);
    when(terminal.consume(any(), any()))
        .thenAnswer(inv ->
            Mono.defer(() -> {
              threads.add(Thread.currentThread().getName());
              return ((Flux<Message<?>>) inv.getArgument(0))
                  .doOnNext(_ -> threads.add(Thread.currentThread().getName()))
                  .then();
            }));
    final WorkflowNode node = new WorkflowNode(NODE_ID, "terminal", Map.of());
    final Flux<Message<?>> one = Flux.just(DefaultMessage.create(UUID.randomUUID(), "data"));
    final AssemblyContext context = buildContext(one);
    when(streamTopologyDecorator.mergeParentStreams(any(), any(), any(ParentEdgeInfo[].class)))
        .thenReturn(one);
    strategy
        .createAssembler(node, terminal, Duration.ofSeconds(5), 0, 1024, new ParentEdgeInfo[0])
        .assemble(context);
    StepVerifier.create(context.terminals().getFirst()).verifyComplete();
    assertThat(threads).hasSize(2);
    return threads;
  }

  // ── helpers ───────────────────────────────────────────────────────────────

  private AssemblyContext buildContext(final Flux<Message<?>> parentStream) {
    return buildContext(parentStream, new ReactiveControlValve());
  }

  @SuppressWarnings("unchecked")
  private AssemblyContext buildContext(
      final Flux<Message<?>> parentStream, final ReactiveControlValve runValve) {
    final Flux<Message<?>>[] streams = new Flux[] {parentStream};
    return buildContextWithStreams(streams, runValve);
  }

  private AssemblyContext buildContextWithStreams(final Flux<Message<?>>[] streams) {
    return buildContextWithStreams(streams, new ReactiveControlValve());
  }

  private AssemblyContext buildContextWithStreams(
      final Flux<Message<?>>[] streams, final ReactiveControlValve runValve) {
    final ExecutionControl control =
        new ExecutionControl(
            SESSION_ID,
            WORKFLOW_ID,
            EXECUTION_ID,
            null,
            Map.of(),
            Sinks.one(),
            runValve,
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            new AtomicBoolean());

    return new AssemblyContext(
        EXECUTION_ID,
        SESSION_ID,
        WORKFLOW_ID,
        Map.of(),
        control,
        streams,
        new ArrayList<>(),
        new ArrayList<>(),
        new ArrayList<>());
  }
}
