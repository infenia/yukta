// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.processor;

import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.RestartFromNodeCommand;
import com.infenia.yukta.plugin.store.NodeCheckpointStore;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.archive.ArchivedExecution;
import com.infenia.yukta.service.archive.ExecutionArchive;
import com.infenia.yukta.service.control.gateway.RestartCompletionSink;
import com.infenia.yukta.service.orchestrator.RestartPlan;
import com.infenia.yukta.service.orchestrator.WorkflowOrchestrator;
import com.infenia.yukta.service.runtime.AdmissionKeys;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.ExecutionScheduler;
import com.infenia.yukta.service.runtime.RunLauncher;
import com.infenia.yukta.service.runtime.store.ExecutionControlStore;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Processor for restart from node commands.
 *
 * <p>Stops the current execution and restarts from a specific node, using the last checkpoint
 * messages from parent nodes. The new execution is detached ({@code
 * subscribeOn(boundedElastic()).subscribe()}) so this processor reports completion as soon as the
 * new execution is subscribed, not once it finishes.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RestartFromNodeCommandProcessor {

  /** The execution control registry, used to stop the old run if it is still going. */
  private final ExecutionControlStore registry;

  /** Keeps recent executions, running or finished, restartable. */
  private final ExecutionArchive archive;

  /** The orchestrator that runs the restarted execution. */
  private final WorkflowOrchestrator orchestrator;

  /** The recorded output of every node of the old execution. */
  private final NodeCheckpointStore checkpointStore;

  /** Refuses a restart of a finished run that could neither run nor be queued. */
  private final ExecutionScheduler scheduler;

  /** Works out which concurrency key a restarted run claims. */
  private final AdmissionKeys admissionKeys;

  /** Receives the outcome of the restart. */
  private final RestartCompletionSink completionSink;

  /** Starts the new run so a shutdown can cancel it and a failed build gives its slot back. */
  private final RunLauncher launcher;

  /** Applies the command. */
  public Mono<Void> process(final RestartFromNodeCommand restart) {

    return Mono.defer(() -> restart(restart))
        .then(Mono.<Void>empty())
        .onErrorResume(e -> {
          log.atError()
              .addKeyValue("executionId", restart.executionId())
              .addKeyValue("fromNodeId", restart.fromNodeId())
              .setCause(e)
              .log("Restart from node failed");
          completionSink.completeRestartFailure(restart.newExecutionId(), e);
          return Mono.error(e);
        });
  }

  private Mono<Void> restart(final RestartFromNodeCommand restart) {
    final ArchivedExecution archived =
        archive
            .find(restart.executionId())
            .orElseThrow(() ->
                new NotFoundException(
                    "Execution not found or no longer restartable: " + restart.executionId()));
    final RestartPlan plan = RestartPlan.compute(archived.prepared(), restart.fromNodeId());
    final boolean live = registry.findByExecutionId(restart.executionId()).isPresent();
    return Flux.fromIterable(plan.boundary())
        .concatMap(nodeId -> checkBoundary(restart, live, nodeId))
        .then(Mono.defer(() -> startFrom(restart, archived, plan)));
  }

  private Mono<Void> checkBoundary(
      final RestartFromNodeCommand restart, final boolean live, final String nodeId) {
    final Mono<Boolean> unfinished =
        live
            ? checkpointStore.finishedAsync(restart.executionId(), nodeId).map(done -> !done)
            : Mono.just(false);
    return unfinished.flatMap(notDone -> {
      if (notDone) {
        return Mono.error(
            new IllegalArgumentException(
                "Cannot restart from '"
                    + restart.fromNodeId()
                    + "': node '"
                    + nodeId
                    + "' has not finished yet, so its output is still being recorded"));
      }
      return checkpointStore
          .completeAsync(restart.executionId(), nodeId)
          .filter(complete -> !complete)
          .flatMap(_ ->
              Mono.<Void>error(
                  new IllegalArgumentException(
                      "Cannot restart from '"
                          + restart.fromNodeId()
                          + "': the recorded output of node '"
                          + nodeId
                          + "' was larger than the retention limit and is incomplete")));
    });
  }

  private Mono<Void> startFrom(
      final RestartFromNodeCommand restart,
      final ArchivedExecution archived,
      final RestartPlan plan) {
    return Flux.fromIterable(plan.boundary())
        .concatMap(nodeId ->
            checkpointStore
                .getAll(restart.executionId(), nodeId)
                .collectList()
                .map(messages -> Map.entry(nodeId, messages)))
        .collectMap(Map.Entry::getKey, Map.Entry::getValue)
        .flatMap(outputs -> start(restart, archived, outputs))
        .then();
  }

  private Mono<Void> start(
      final RestartFromNodeCommand restart,
      final ArchivedExecution archived,
      final Map<String, List<Message<?>>> outputs) {
    return admissionKeys
        .claim(archived.sessionId(), archived.workflowId(), archived.payload())
        .map(Optional::of)
        .defaultIfEmpty(Optional.empty())
        .flatMap(claim -> start(restart, archived, outputs, claim.orElse(null)));
  }

  private Mono<Void> start(
      final RestartFromNodeCommand restart,
      final ArchivedExecution archived,
      final Map<String, List<Message<?>>> outputs,
      final ExecutionScheduler.@Nullable Claims claim) {
    final Optional<ExecutionControl> running = registry.findByExecutionId(restart.executionId());
    // The slot is taken before the new id is reported and before a live old run is stopped, so
    // two restarts cannot both use the last one and a refusal leaves the old run going. A live
    // run hands its slot over: the new one may take it while the old one ends.
    final ExecutionScheduler.Admission admission =
        running.isPresent()
            ? scheduler.transfer(archived.sessionId(), archived.workflowId(), claim)
            : scheduler.acquireRerun(
                archived.sessionId(),
                archived.workflowId(),
                ExecutionScheduler.priorityOf(archived.payload()),
                restart.newExecutionId(),
                claim);
    return admission.refused()
        ? admission.permit().then()
        : launch(restart, archived, outputs, running, admission);
  }

  private Mono<Void> launch(
      final RestartFromNodeCommand restart,
      final ArchivedExecution archived,
      final Map<String, List<Message<?>>> outputs,
      final Optional<ExecutionControl> running,
      final ExecutionScheduler.@Nullable Admission admission) {
    // If the old run is still going it is stopped first, so it cannot repeat side effects.
    running.ifPresent(control -> {
      registry.remove(control.executionId());
      control.kill();
    });

    launcher.launch(
        restart.newExecutionId(),
        () ->
            completionSink
                .reportingStart(
                    restart.newExecutionId(),
                    orchestrator.restartFromNode(
                        archived.sessionId(),
                        archived.workflowId(),
                        restart.executionId(),
                        restart.newExecutionId(),
                        archived.prepared(),
                        restart.fromNodeId(),
                        outputs,
                        admission),
                    () -> registry.findByExecutionId(restart.newExecutionId()).isPresent())
                .subscribeOn(Schedulers.boundedElastic()),
        admission);

    log.atInfo()
        .addKeyValue("oldExecutionId", restart.executionId())
        .addKeyValue("newExecutionId", restart.newExecutionId())
        .addKeyValue("fromNodeId", restart.fromNodeId())
        .addKeyValue("definitionVersion", archived.definitionVersion())
        .log("Restarted execution from node");
    return Mono.empty();
  }
}
