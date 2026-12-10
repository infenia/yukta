// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.processor;

import com.infenia.yukta.plugin.control.ExecutionControlCommand.RestartCommand;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.archive.ArchivedExecution;
import com.infenia.yukta.service.archive.ExecutionArchive;
import com.infenia.yukta.service.control.gateway.RestartCompletionSink;
import com.infenia.yukta.service.orchestrator.WorkflowOrchestrator;
import com.infenia.yukta.service.runtime.AdmissionKeys;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.ExecutionScheduler;
import com.infenia.yukta.service.runtime.RunLauncher;
import com.infenia.yukta.service.runtime.store.ExecutionControlStore;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Processor for restart commands.
 *
 * <p>Stops the current execution and restarts the entire workflow from the beginning with the
 * original payload. The new execution is detached ({@code
 * subscribeOn(boundedElastic()).subscribe()}) so this processor reports completion as soon as the
 * new execution is subscribed, not once it finishes — matching how {@code
 * DefaultControlBusGateway.prepareAndExecute} starts a normal (non-restart) execution.
 *
 * <p>Restarts are serialized per execution ID: only one restart can proceed at a time for a given
 * execution. The handoff is atomic: unregister and stop signals are emitted synchronously within
 * the Mono.defer block before the new execution Mono is even created, ensuring these operations
 * complete before the replacement begins. If unregister/stop fails, the exception propagates
 * immediately and prevents the new execution from being subscribed.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RestartCommandProcessor {

  /** The execution control registry for accessing execution control state. */
  private final ExecutionControlStore registry;

  /** Keeps recent executions, running or finished, restartable. */
  private final ExecutionArchive archive;

  /** The workflow orchestrator for restarting workflows. */
  private final WorkflowOrchestrator orchestrator;

  /** Refuses a restart of a finished run that could neither run nor be queued. */
  private final ExecutionScheduler scheduler;

  /** Works out which concurrency key a restarted run claims. */
  private final AdmissionKeys admissionKeys;

  /** Reports the outcome of a restart back to the awaiting gateway caller. */
  private final RestartCompletionSink completionSink;

  /** Starts the new run so a shutdown can cancel it and a failed build gives its slot back. */
  private final RunLauncher launcher;

  /** Applies the command. */
  public Mono<Void> process(final RestartCommand restart) {

    // The command sequencer runs the commands of one execution one after the other.
    return executeAtomicRestart(restart);
  }

  private Mono<Void> executeAtomicRestart(final RestartCommand restart) {
    return Mono.fromSupplier(() ->
            archive
                .find(restart.executionId())
                .orElseThrow(() ->
                    new NotFoundException(
                        "Execution not found or no longer restartable: " + restart.executionId())))
        .flatMap(archived -> performAtomicHandoff(archived, restart))
        .then(Mono.<Void>empty())
        .onErrorResume(e -> {
          log.atError()
              .addKeyValue("executionId", restart.executionId())
              .setCause(e)
              .log("Restart failed");
          completionSink.completeRestartFailure(restart.newExecutionId(), e);
          // Failing the command, not only the caller's wait, is what the audit records.
          return Mono.error(e);
        });
  }

  private Mono<Void> performAtomicHandoff(
      final ArchivedExecution archived, final RestartCommand restart) {
    return admissionKeys
        .claim(archived.sessionId(), archived.workflowId(), archived.payload())
        .map(Optional::of)
        .defaultIfEmpty(Optional.empty())
        .flatMap(claim -> performAtomicHandoff(archived, restart, claim.orElse(null)));
  }

  private Mono<Void> performAtomicHandoff(
      final ArchivedExecution archived,
      final RestartCommand restart,
      final ExecutionScheduler.@Nullable Claims claim) {
    return Mono.defer(() -> {
      final Optional<ExecutionControl> running = registry.findByExecutionId(restart.executionId());
      // The slot is taken now, before the new id is reported and before a live old run is
      // stopped, so two restarts cannot both use the last one and a refusal leaves the old run
      // going. A live run hands its slot over: the new one may take it while the old one ends.
      final ExecutionScheduler.Admission admission =
          running.isPresent()
              ? scheduler.transfer(archived.sessionId(), archived.workflowId(), claim)
              : scheduler.acquireRerun(
                  archived.sessionId(),
                  archived.workflowId(),
                  ExecutionScheduler.priorityOf(archived.payload()),
                  restart.newExecutionId(),
                  claim);
      if (admission.refused()) {
        return admission.permit().then();
      }
      // If the old run is still going it is stopped first, so it cannot repeat effects.
      running.ifPresent(control -> {
        registry.remove(control.executionId());
        control.kill();
      });
      start(archived, restart, admission);
      return Mono.empty();
    });
  }

  private void start(
      final ArchivedExecution archived,
      final RestartCommand restart,
      final ExecutionScheduler.@Nullable Admission admission) {
    launcher.launch(
        restart.newExecutionId(),
        () ->
            completionSink
                .reportingStart(
                    restart.newExecutionId(),
                    orchestrator.execute(
                        archived.sessionId(),
                        archived.workflowId(),
                        restart.newExecutionId(),
                        archived.prepared(),
                        archived.payload(),
                        admission),
                    () -> registry.findByExecutionId(restart.newExecutionId()).isPresent())
                .subscribeOn(Schedulers.boundedElastic()),
        admission);

    log.atInfo()
        .addKeyValue("oldExecutionId", restart.executionId())
        .addKeyValue("newExecutionId", restart.newExecutionId())
        .addKeyValue("workflowId", archived.workflowId())
        .addKeyValue("definitionVersion", archived.definitionVersion())
        .log("Restarted execution");
  }
}
