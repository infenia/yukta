// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.orchestrator.strategy;

import com.infenia.yukta.message.Message;
import com.infenia.yukta.message.channel.NodeMessageChannelProvider;
import com.infenia.yukta.model.execution.TaskStatus;
import com.infenia.yukta.model.workflow.NodePolicy;
import com.infenia.yukta.model.workflow.ParentEdgeInfo;
import com.infenia.yukta.model.workflow.WorkflowNode;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.Plugin;
import com.infenia.yukta.plugin.core.WorkflowContext;
import com.infenia.yukta.plugin.type.TerminalPlugin;
import com.infenia.yukta.plugin.util.VariableResolver;
import com.infenia.yukta.service.orchestrator.ResultCollector;
import com.infenia.yukta.service.orchestrator.assembly.ExecutionContextBuilder;
import com.infenia.yukta.service.orchestrator.assembly.NodeAssembler;
import com.infenia.yukta.service.orchestrator.stream.NodeActivity;
import com.infenia.yukta.service.orchestrator.stream.NodeInputs;
import com.infenia.yukta.service.orchestrator.stream.NodeStreams;
import com.infenia.yukta.service.orchestrator.stream.NodeTimeouts;
import com.infenia.yukta.service.orchestrator.stream.StreamTopologyDecorator;
import com.infenia.yukta.service.orchestrator.stream.UpstreamFailure;
import com.infenia.yukta.service.orchestrator.tracker.TaskTrackerService;
import com.infenia.yukta.service.result.ExecutionResultService;
import com.infenia.yukta.service.runtime.store.ActivePluginRegistry;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

/** Strategy for assembling terminal nodes that finalize workflow execution. */
@Slf4j
@Component
@Order(3)
@RequiredArgsConstructor
@SuppressWarnings({"PMD.AvoidDuplicateLiterals", "PMD.ExcessiveImports"})
public class TerminalNodeAssemblerStrategy implements NodeAssemblerStrategy {

  /** Log key for node ID. */
  private static final String LOG_KEY_NODE_ID = "nodeId";

  /** Log key for parent edge count. */
  private static final String LOG_KEY_PARENT_EDGE_COUNT = "parentEdgeCount";

  /** The task tracker service for tracking node execution. */
  private final TaskTrackerService tracker;

  /** The virtual thread scheduler for non-blocking execution. */
  private final Scheduler virtualThreadScheduler;

  /** The stream topology decorator for customizing stream behavior. */
  private final StreamTopologyDecorator streamTopologyDecorator;

  /** The node message channel provider for creating message channels. */
  private final NodeMessageChannelProvider channelProvider;

  /** The registry of plugin instances actively servicing workflow nodes. */
  private final ActivePluginRegistry activePluginRegistry;

  /** Resolves expressions in the node config, for a timeout that depends on the first input. */
  private final VariableResolver variableResolver;

  /** Follows what reaches each terminal, for clients that stream the execution's result. */
  private final ExecutionResultService resultService;

  @Override
  public boolean supports(final Plugin plugin, final boolean hasParents) {
    final boolean isSupported = plugin instanceof TerminalPlugin;
    if (isSupported) {
      log.atDebug()
          .addKeyValue("pluginType", plugin.getClass().getSimpleName())
          .log("TerminalNodeAssemblerStrategy supports this plugin");
    }
    return isSupported;
  }

  @Override
  public NodeAssembler createAssembler(
      final WorkflowNode node,
      final Plugin plugin,
      final Duration timeout,
      final int index,
      final int bufferSize,
      final ParentEdgeInfo... parentEdges) {
    final NodePolicy policy = NodePolicy.from(node.config());

    log.atDebug()
        .addKeyValue(LOG_KEY_NODE_ID, node.nodeId())
        .addKeyValue(LOG_KEY_PARENT_EDGE_COUNT, parentEdges.length)
        .addKeyValue("pluginType", plugin.getClass().getSimpleName())
        .addKeyValue("isBlocking", plugin.isBlocking())
        .addKeyValue("timeoutMs", timeout.toMillis())
        .log("Creating terminal node assembler");

    return context -> {
      // per-node state belongs to one run, so each run gets its own instance
      final TerminalPlugin terminal =
          NodePlugins.forNode((TerminalPlugin) plugin, TerminalPlugin.class, node.config());
      final var control = context.control();
      final AtomicLong received = new AtomicLong();

      log.atDebug()
          .addKeyValue(LOG_KEY_NODE_ID, node.nodeId())
          .addKeyValue("executionId", context.executionId())
          .log("Merging input from parent streams for terminal node");

      final Flux<Message<?>> mergedInput =
          streamTopologyDecorator.mergeParentStreams(
              policy.trigger(), context.streams(), parentEdges);

      final Flux<Message<?>> safeInput =
          control.applyPreProcessingControls(node.nodeId(), mergedInput);

      // The idle clock starts at the terminal's first input and holds while paused.
      final NodeActivity activity = new NodeActivity();
      // RUNNING at the first input, like a processor, not when the pipeline is subscribed
      activity.onFirstTouch(() ->
          tracker.emitTaskStatusEvent(
              context.executionId(),
              node.nodeId(),
              node.type(),
              TaskStatus.RUNNING,
              Collections.emptyMap()));
      final Flux<Message<?>> guardedInput =
          activity
              .guard(
                  NodeTimeouts.retimeOnFirstInput(
                      NodeInputs.recordFirst(
                              safeInput.doOnNext(_ -> activity.touch()),
                              tracker,
                              context.executionId(),
                              node)
                          .onErrorMap(UpstreamFailure::mark),
                      node,
                      plugin,
                      variableResolver,
                      activity),
                  timeout,
                  policy.deadline(),
                  virtualThreadScheduler,
                  () -> control.isPaused(node.nodeId()))
              .transformDeferredContextual((flux, ctx) -> {
                final ResultCollector collector = ctx.getOrDefault("resultCollector", null);
                final Flux<Message<?>> published =
                    flux.doOnNext(message -> {
                      received.incrementAndGet();
                      resultService.publish(
                          context.executionId(), node.nodeId(), message.payload());
                    });
                if (collector != null) {
                  log.atDebug()
                      .addKeyValue(LOG_KEY_NODE_ID, node.nodeId())
                      .log("Terminal node is collecting results");
                  // a parent waiting on this run as a sub-workflow learns where it ended
                  return published
                      .doOnNext(collector::add)
                      .doOnComplete(
                          () -> reportCompletion(collector, terminal, node, received.get()));
                }
                return published;
              });
      // subscribeOn moves only the subscription; a blocking terminal needs its elements moved too
      final Flux<Message<?>> inputToTerminal =
          terminal.isBlocking() ? guardedInput.publishOn(virtualThreadScheduler, 1) : guardedInput;

      log.atDebug()
          .addKeyValue(LOG_KEY_NODE_ID, node.nodeId())
          .addKeyValue("executionId", context.executionId())
          .log("Consuming stream with terminal plugin");

      tracker.recordPluginStart(context.executionId());
      Mono<Void> completion =
          terminal.consume(
              channelProvider
                  .channelFor(node.nodeId(), node.config())
                  .inbound(node.nodeId(), context.executionId(), inputToTerminal),
              NodeConfig.of(node.config()));
      // A long-running terminal tells the engine it is alive (see WorkflowContext.HEARTBEAT_KEY).
      final Runnable heartbeat = activity::touch;
      // The run and node are written like for a processor, so a terminal that takes a gateway
      // (NOTIFY_TERMINAL raising an inbox notification) acts as this node and no other.
      completion =
          completion.contextWrite(ctx ->
              ctx.put(WorkflowContext.HEARTBEAT_KEY, heartbeat)
                  .put(ExecutionContextBuilder.CTX_SESSION_ID, context.sessionId())
                  .put(ExecutionContextBuilder.CTX_WORKFLOW_ID, context.workflowId())
                  .put(ExecutionContextBuilder.CTX_EXECUTION_ID, context.executionId())
                  .put(ExecutionContextBuilder.CTX_NODE_ID, node.nodeId()));
      // The input guard above ends with the input; the idle timeout and the deadline must also
      // cover what the terminal does after its last element (a flush, a call that never returns).
      completion =
          Mono.from(
              activity.guard(
                  completion.flux(),
                  timeout,
                  policy.deadline(),
                  virtualThreadScheduler,
                  () -> control.isPaused(node.nodeId())));
      if (terminal.isBlocking()) {
        log.atDebug()
            .addKeyValue(LOG_KEY_NODE_ID, node.nodeId())
            .log("Subscribing blocking terminal to virtual thread scheduler");
        completion = completion.subscribeOn(virtualThreadScheduler);
      }

      completion =
          StreamAssemblyHelper.withPluginLifecycle(
              completion,
              context.workflowId(),
              context.executionId(),
              node.nodeId(),
              plugin,
              activePluginRegistry);

      completion =
          completion
              // A parent waiting on this run as a sub-workflow learns where it ended.
              .doOnSubscribe(s -> {
                log.atDebug()
                    .addKeyValue(LOG_KEY_NODE_ID, node.nodeId())
                    .addKeyValue("executionId", context.executionId())
                    .log("Terminal node execution started");
              })
              .doOnSuccess(v -> {
                log.atInfo()
                    .addKeyValue(LOG_KEY_NODE_ID, node.nodeId())
                    .addKeyValue("executionId", context.executionId())
                    .log("Terminal node execution completed successfully");
                // like a processor: a terminal no input reached did not run
                tracker.emitTaskStatusEvent(
                    context.executionId(),
                    node.nodeId(),
                    node.type(),
                    received.get() > 0 ? TaskStatus.SUCCESS : TaskStatus.SKIPPED,
                    completionMetadata(terminal, node.config(), received.get()));
                resultService.nodeEnd(
                    context.executionId(),
                    node.nodeId(),
                    (received.get() > 0 ? TaskStatus.SUCCESS : TaskStatus.SKIPPED).name());
              })
              .doOnError(e -> {
                log.atWarn()
                    .addKeyValue(LOG_KEY_NODE_ID, node.nodeId())
                    .addKeyValue("executionId", context.executionId())
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .log("Terminal node execution failed", e);
                tracker.emitTaskStatusEvent(
                    context.executionId(),
                    node.nodeId(),
                    node.type(),
                    NodeStreams.failureStatus(e),
                    NodeStreams.failureMetadataOf(e));
                resultService.nodeEnd(
                    context.executionId(), node.nodeId(), NodeStreams.failureStatus(e).name());
              })
              .doOnCancel(() -> {
                tracker.emitTaskStatusEvent(
                    context.executionId(),
                    node.nodeId(),
                    node.type(),
                    TaskStatus.CANCELLED,
                    Collections.emptyMap());
                resultService.nodeEnd(
                    context.executionId(), node.nodeId(), TaskStatus.CANCELLED.name());
              });

      context.terminals().add(completion);
    };
  }

  /** Hands a reached terminal's completion to the parent run waiting on this one. */
  private static void reportCompletion(
      final ResultCollector collector,
      final TerminalPlugin terminal,
      final WorkflowNode node,
      final long received) {
    if (received > 0) {
      collector.addCompletion(node.nodeId(), completionMetadata(terminal, node.config(), received));
    }
  }

  /** Tells whether the terminal was reached, and how the run ended there. */
  @SuppressWarnings("PMD.UseConcurrentHashMap")
  private static Map<String, Object> completionMetadata(
      final TerminalPlugin terminal, final Map<String, Object> config, final long received) {
    final Map<String, Object> metadata = new HashMap<>();
    metadata.put("reached", received > 0);
    if (received > 0) {
      metadata.putAll(terminal.completionMetadata(NodeConfig.of(config)));
    }
    return metadata;
  }
}
