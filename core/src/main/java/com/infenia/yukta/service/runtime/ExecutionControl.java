// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.runtime;

import com.infenia.yukta.message.Message;
import com.infenia.yukta.model.workflow.PreparedWorkflow;
import com.infenia.yukta.service.runtime.valve.ReactiveControlValve;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Runtime handle for a live workflow execution.
 *
 * <p>Registered in {@link com.infenia.yukta.service.runtime.store.ExecutionControlStore} when an
 * execution starts and removed when it finishes. The {@code DirectiveDispatcher} looks up this
 * record to apply stop, restart, or restart-from-node directives without coupling to the
 * orchestrator's internal state.
 *
 * <p>Control hierarchy:
 *
 * <ul>
 *   <li><strong>safeStopSink:</strong> Drain & stop; completes streams after inflight work
 *   <li><strong>globalPauseValve:</strong> Pauses all nodes via backpressure
 *   <li><strong>nodeImmediateStopSinks:</strong> Per-node hard stop
 *   <li><strong>nodeSafeStopSinks:</strong> Per-node drain & stop
 *   <li><strong>nodePauseValves:</strong> Per-node pause via backpressure
 *   <li><strong>nodeSkipFlags:</strong> Per-node bypass (skip processing, pass through)
 * </ul>
 *
 * @param sessionId the session that owns this execution
 * @param workflowId the workflow being executed
 * @param executionId the unique execution identifier
 * @param prepared the prepared workflow (definition, plugin cache, topology)
 * @param payload the original trigger payload used to start the execution
 * @param safeStopSink drain & stop completes streams after inflight work
 * @param globalPauseValve pauses all nodes via backpressure
 * @param nodeImmediateStopSinks per-node hard stop (keyed by nodeId)
 * @param nodeSafeStopSinks per-node drain & stop (keyed by nodeId)
 * @param nodePauseValves per-node pause (keyed by nodeId)
 * @param nodeSkipFlags per-node bypass flags (keyed by nodeId)
 * @param stopRequested set when a stop was requested, so a run that ends after a drain is reported
 *     as stopped rather than successful
 */
@Slf4j
@SuppressFBWarnings("EI_EXPOSE_REP")
public record ExecutionControl(
    String sessionId,
    String workflowId,
    String executionId,
    PreparedWorkflow prepared,
    Map<String, Object> payload,
    Sinks.One<Void> safeStopSink,
    ReactiveControlValve globalPauseValve,
    Map<String, Sinks.One<Void>> nodeImmediateStopSinks,
    Map<String, Sinks.One<Void>> nodeSafeStopSinks,
    Map<String, ReactiveControlValve> nodePauseValves,
    Map<String, AtomicBoolean> nodeSkipFlags,
    AtomicBoolean stopRequested) {

  /** Compact constructor: makes all maps immutable and enforces field consistency. */
  public ExecutionControl {
    payload = Collections.unmodifiableMap(new HashMap<>(payload));
    nodeImmediateStopSinks = Map.copyOf(nodeImmediateStopSinks);
    nodeSafeStopSinks = Map.copyOf(nodeSafeStopSinks);
    nodePauseValves = Map.copyOf(nodePauseValves);
    nodeSkipFlags = Map.copyOf(nodeSkipFlags);
  }

  @Override
  public Map<String, Sinks.One<Void>> nodeImmediateStopSinks() {
    return Collections.unmodifiableMap(nodeImmediateStopSinks);
  }

  @Override
  public Map<String, Sinks.One<Void>> nodeSafeStopSinks() {
    return Collections.unmodifiableMap(nodeSafeStopSinks);
  }

  @Override
  public Map<String, ReactiveControlValve> nodePauseValves() {
    return Collections.unmodifiableMap(nodePauseValves);
  }

  @Override
  public Map<String, AtomicBoolean> nodeSkipFlags() {
    return Collections.unmodifiableMap(nodeSkipFlags);
  }

  /**
   * Whether a node is currently held by a pause, either its own or the whole run's.
   *
   * @param nodeId the node
   * @return true while the node or the run is paused (step mode counts as paused)
   */
  public boolean isPaused(final String nodeId) {
    final ReactiveControlValve nodeValve = nodePauseValves.get(nodeId);
    return isRunPaused() || (nodeValve != null && nodeValve.isPaused());
  }

  /**
   * Whether the whole run is paused.
   *
   * @return true while the global pause valve is closed
   */
  public boolean isRunPaused() {
    return globalPauseValve != null && globalPauseValve.isPaused();
  }

  /**
   * Holds elements back while the run or the node is paused, one element at a time.
   *
   * <p>Because it asks for a single element at a time, a pause stops the flow upstream
   * (backpressure) instead of letting a prefetch buffer drain, and each step releases exactly one
   * element.
   *
   * @param nodeId the target node
   * @param flux the stream to gate
   * @return the gated stream, or {@code flux} itself when the node has no valves
   */
  public Flux<Message<?>> applyPassageGate(final String nodeId, final Flux<Message<?>> flux) {
    final ReactiveControlValve nodeValve = nodePauseValves.get(nodeId);
    if (globalPauseValve == null && nodeValve == null) {
      return flux;
    }
    return flux.concatMap(message -> passage(nodeValve, message).thenReturn(message), 1);
  }

  private Mono<Boolean> passage(final ReactiveControlValve nodeValve, final Message<?> message) {
    final Mono<Boolean> global =
        globalPauseValve == null ? Mono.just(true) : globalPauseValve.allowPassage();
    return nodeValve == null ? global : global.then(nodeValve.allowPassage(message));
  }

  /**
   * Applies pre-processing controls (pause/step gate, then safe stop) to input stream.
   *
   * <p>Applied before stream enters Processor or Terminal plugin. Severs upstream connection but
   * allows inflight work to finish.
   *
   * @param nodeId the target node
   * @param inputFlux the incoming flux
   * @return flux with safe-stop logic applied
   */
  public Flux<Message<?>> applyPreProcessingControls(
      final String nodeId, final Flux<Message<?>> inputFlux) {
    final Sinks.One<Void> safeSink = nodeSafeStopSinks.get(nodeId);

    Flux<Message<?>> result = applyPassageGate(nodeId, inputFlux);

    if (safeSink != null) {
      result = result.takeUntilOther(safeSink.asMono());
    }

    return result;
  }

  /**
   * Applies post-processing controls (immediate stop) to output stream.
   *
   * <p>Applied after the plugin generates or processes data. Pause and step are not applied here:
   * they gate a node's input (see {@link #applyPassageGate}).
   *
   * @param nodeId the target node
   * @param outputFlux the outgoing flux
   * @return flux with immediate-stop logic applied
   */
  public Flux<Message<?>> applyPostProcessingControls(
      final String nodeId, final Flux<Message<?>> outputFlux) {
    final Sinks.One<Void> immediateSink = nodeImmediateStopSinks.get(nodeId);
    Flux<Message<?>> result = outputFlux;

    if (immediateSink != null) {
      result = result.takeUntilOther(immediateSink.asMono());
    }

    return result;
  }

  /** Marks that a stop was asked for, so a run that ends after a drain is reported as stopped. */
  public void requestStop() {
    stopRequested().set(true);
  }

  /**
   * Ends the run at once: marks the stop and completes the safe-stop sink. The caller removes it
   * from the store of live runs; stopping twice changes nothing.
   */
  public void kill() {
    requestStop();
    safeStopSink().tryEmitEmpty();
  }
}
