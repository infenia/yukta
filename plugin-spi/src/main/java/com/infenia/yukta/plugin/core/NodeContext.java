// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.core;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;

/**
 * Where a plugin is running: the run and node it works for, and the engine's callbacks. The engine
 * puts it in the Reactor context of every node; a plugin reads it with {@link #current()} (or
 * {@link #from(ContextView)} inside {@code deferContextual}), never by context keys, which belong
 * to the engine and may change. Outside a run (a unit test, a direct call) every id is {@code null}
 * and the callbacks do nothing.
 *
 * @param sessionId the session of the run
 * @param workflowId the workflow of the run
 * @param executionId the run
 * @param nodeId the node
 * @param tenant the tenant, when the server runs several
 * @param runPayload what the run was started with
 * @param heartbeat tells the engine the plugin is alive, which restarts the node's idle timeout
 * @param log takes live log lines of the node
 * @since 0.1.0
 */
public record NodeContext(
    @Nullable String sessionId,
    @Nullable String workflowId,
    @Nullable String executionId,
    @Nullable String nodeId,
    @Nullable String tenant,
    @Nullable Object runPayload,
    Runnable heartbeat,
    PluginLogSink log) {

  // The keys the engine writes. Plugins read NodeContext, not these.
  private static final String SESSION_ID = "sessionId";
  private static final String WORKFLOW_ID = "workflowId";
  private static final String EXECUTION_ID = "executionId";
  private static final String NODE_ID = "nodeId";
  private static final String TENANT = "tenant";
  private static final String PAYLOAD = "payload";

  /** Outside a run: no ids, callbacks that do nothing. */
  public static final NodeContext NONE =
      new NodeContext(null, null, null, null, null, null, () -> {}, PluginLogSink.NOOP);

  /** Checks the callbacks. */
  public NodeContext {
    Objects.requireNonNull(heartbeat, "heartbeat");
    Objects.requireNonNull(log, "log");
  }

  /**
   * The context of the node this code runs in.
   *
   * @return it; {@link #NONE}-like outside a run
   */
  public static Mono<NodeContext> current() {
    return Mono.deferContextual(ctx -> Mono.just(from(ctx)));
  }

  /**
   * Reads the node context from a Reactor context.
   *
   * @param ctx the Reactor context
   * @return the node context; ids the context does not hold are {@code null}
   */
  public static NodeContext from(final ContextView ctx) {
    return new NodeContext(
        text(ctx, SESSION_ID),
        text(ctx, WORKFLOW_ID),
        text(ctx, EXECUTION_ID),
        text(ctx, NODE_ID),
        text(ctx, TENANT),
        ctx.getOrDefault(PAYLOAD, null),
        ctx.getOrEmpty(WorkflowContext.HEARTBEAT_KEY)
            .filter(Runnable.class::isInstance)
            .map(Runnable.class::cast)
            .orElse(NONE.heartbeat()),
        ctx.getOrEmpty(WorkflowContext.LOG_SINK_KEY)
            .filter(PluginLogSink.class::isInstance)
            .map(PluginLogSink.class::cast)
            .orElse(PluginLogSink.NOOP));
  }

  /**
   * Whether this is a node of a run, rather than a test or a direct call.
   *
   * @return true when the engine set the run and node
   */
  public boolean inRun() {
    return executionId != null && nodeId != null;
  }

  private static @Nullable String text(final ContextView ctx, final String key) {
    return ctx.getOrEmpty(key).map(Object::toString).orElse(null);
  }
}
