// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.session;

import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.model.session.SessionConfigData;
import com.infenia.yukta.model.session.SessionConfigResponse;
import com.infenia.yukta.model.session.SessionSnapshot;
import com.infenia.yukta.model.session.SessionSummary;
import com.infenia.yukta.model.supervisor.SupervisorRef;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.service.ConditionalWrites;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.control.SupervisedControl;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.orchestrator.preparator.WorkflowPreparator;
import com.infenia.yukta.service.sessionstore.InternalSessions;
import com.infenia.yukta.service.sessionstore.SessionConfigStore;
import com.infenia.yukta.service.supervisor.DefinitionSupervisors;
import com.infenia.yukta.service.supervisor.SettingsValidationException;
import com.infenia.yukta.service.supervisor.SupervisorService;
import com.infenia.yukta.service.workflow.ConfigRedactor;
import com.infenia.yukta.service.workflow.store.PreparedWorkflowCache;
import com.infenia.yukta.service.workflow.store.SaveAndPrepare;
import com.infenia.yukta.service.workflow.store.WorkflowDefinitionStore;
import com.infenia.yukta.validation.SessionId;
import com.infenia.yukta.validation.WorkflowId;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Service for managing session lifecycle and configuration. */
@Slf4j
@Service
@Validated
@RequiredArgsConstructor
@SuppressWarnings({"PMD.CouplingBetweenObjects", "PMD.ExcessiveImports", "PMD.TooManyMethods"})
public class SessionService {

  /** The session configuration store for persisting session settings. */
  private final SessionConfigStore configService;

  /** The control bus gateway for managing workflow execution control. */
  private final ControlBusGateway controlBus;

  /** Applies the commands the session service sends. */
  private final SupervisedControl control;

  /** The workflow definition store for accessing workflow definitions. */
  private final WorkflowDefinitionStore workflowDefinitionStore;

  /** The prepared workflow cache for invalidating stale compiled workflows. */
  private final PreparedWorkflowCache preparedWorkflowCache;

  /** Prepares (and so validates) every workflow before anything is saved. */
  private final WorkflowPreparator preparator;

  /** Stale workflows removed at the same time. */
  private static final int REMOVAL_CONCURRENCY = 4;

  /** Keeps the supervisors that definitions declare attached; absent where there are none. */
  @Nullable private DefinitionSupervisors definitionSupervisors;

  /** Detaches the supervisors of a deleted session; absent where there are none. */
  @Nullable private SupervisorService supervisors;

  /** Tells which sessions are internal; absent where nothing is hidden. */
  @Nullable private InternalSessions internalSessions;

  /** Keeps secrets out of the entity tags; absent where no plugin is known. */
  @Nullable private ConfigRedactor redactor;

  /**
   * Keeps secrets out of the entity tags.
   *
   * @param configRedactor hides literal secrets
   */
  @Autowired(required = false)
  public void setRedactor(final ConfigRedactor configRedactor) {
    this.redactor = configRedactor;
  }

  /**
   * The entity tag of a session with its workflows.
   *
   * @param session the session
   * @return the tag a write of the session can ask for
   */
  public String etag(final SessionConfigResponse session) {
    return ConditionalWrites.etag(redactor == null ? session : redactor.redact(session));
  }

  /**
   * The entity tag of a workflow.
   *
   * @param workflow the workflow
   * @return the tag a write of the workflow can ask for
   */
  public String etag(final WorkflowDefinition workflow) {
    return ConditionalWrites.etag(redactor == null ? workflow : redactor.redact(workflow));
  }

  /** Runs a write of the whole session in its turn, as far as the caller's If-Match allows. */
  private Mono<Void> sessionWrite(final String sessionId, final Mono<Void> write) {
    return ConditionalWrites.run(
        sessionId, Mono.defer(() -> getSessionConfig(sessionId)).map(this::etag), write);
  }

  /**
   * Runs a write of one workflow in its turn among the writes of its session, as far as the
   * caller's If-Match allows.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param write the write
   * @return completes with the write
   */
  private Mono<Void> workflowWrite(
      final String sessionId, final String workflowId, final Mono<Void> write) {
    return ConditionalWrites.run(
        sessionId,
        Mono.defer(() -> workflowDefinitionStore.find(sessionId, workflowId)).map(this::etag),
        write);
  }

  /**
   * Create or replace one workflow of a session; the other workflows stay as they are.
   *
   * @param sessionId the session
   * @param workflow the workflow
   * @return completes when it is saved and prepared; errors with {@link NotFoundException} for an
   *     unknown session
   */
  public Mono<Void> saveWorkflow(
      @SessionId final String sessionId, @Valid final WorkflowDefinition workflow) {
    final DefinitionSupervisors declared = definitionSupervisors;
    final Mono<Void> save =
        requireSession(sessionId)
            .then(Mono.defer(() -> preparator.prepareWorkflow(workflow)))
            .then(
                Mono.defer(() ->
                    declared == null ? Mono.<Void>empty() : declared.require(sessionId, workflow)))
            .then(
                Mono.defer(() ->
                    SaveAndPrepare.run(
                        workflowDefinitionStore,
                        sessionId,
                        workflow,
                        saved -> controlBus.compileAndCacheWorkflow(sessionId, saved))))
            .then(Mono.defer(() -> reconcileDeclared(sessionId)));
    return workflowWrite(sessionId, workflow.workflowId(), save);
  }

  private Mono<Void> requireSession(final String sessionId) {
    return configService
        .getSessionIds()
        .filter(sessionId::equals)
        .hasElements()
        .flatMap(known ->
            known
                ? Mono.<Void>empty()
                : Mono.error(new NotFoundException("Session not found: " + sessionId)));
  }

  /**
   * Lets the service hide internal sessions from lists and forget what it knew when one changes.
   *
   * @param internal the lookup
   */
  @Autowired(required = false)
  public void setInternalSessions(final InternalSessions internal) {
    this.internalSessions = internal;
  }

  /**
   * Lets the supervisors that sessions and workflows declare be checked, attached and detached.
   *
   * @param declared the reconciler
   */
  @Autowired(required = false)
  public void setDefinitionSupervisors(final DefinitionSupervisors declared) {
    this.definitionSupervisors = declared;
  }

  /** Refuses a session that declares a supervisor that is missing, the server's own or misused. */
  private Mono<Void> checkDeclared(final SessionConfigData data) {
    final DefinitionSupervisors declared = definitionSupervisors;
    return declared == null
        ? Mono.empty()
        : declared
            .check(data)
            .flatMap(issues ->
                issues.isEmpty()
                    ? Mono.<Void>empty()
                    : Mono.error(new SettingsValidationException("Invalid supervisors", issues)));
  }

  /** Attaches what the session declares, and detaches what it no longer does. */
  private Mono<Void> reconcileDeclared(final SessionConfigData data) {
    final DefinitionSupervisors declared = definitionSupervisors;
    return declared == null ? Mono.empty() : declared.apply(data);
  }

  /** Brings the attachments of a session in step with its stored definitions. */
  private Mono<Void> reconcileDeclared(final String sessionId) {
    final DefinitionSupervisors declared = definitionSupervisors;
    return declared == null ? Mono.empty() : declared.reconcile(sessionId);
  }

  /**
   * Lets a deleted session take its attached supervisors with it.
   *
   * @param supervisorService the service that attaches supervisors
   */
  @Autowired(required = false)
  public void setSupervisors(final SupervisorService supervisorService) {
    this.supervisors = supervisorService;
  }

  /**
   * Apply configuration for a session.
   *
   * <p>This method initializes a new session or updates an existing one by applying all
   * configuration data atomically via the store. Workflow preparation is now decoupled to break
   * circular dependencies.
   *
   * @param data the configuration data to apply
   * @return Mono that completes when the configuration is successfully applied and persisted
   */
  public Mono<Void> applyConfig(@Valid final SessionConfigData data) {
    final Mono<Void> staleWorkflowCleanup =
        Mono.defer(() -> workflowDefinitionStore.findAll(data.sessionId()))
            .flatMapMany(existing -> Flux.fromIterable(existing.keySet()))
            .filter(existingWorkflowId -> !data.workflows().containsKey(existingWorkflowId))
            .flatMapDelayError(
                staleWorkflowId ->
                    workflowDefinitionStore
                        .remove(data.sessionId(), staleWorkflowId)
                        .doOnSuccess(_ ->
                            log.atDebug().log(
                                "Removed stale workflow: {} no longer present in config for"
                                    + " session: {}",
                                staleWorkflowId,
                                data.sessionId()))
                        .doOnError(err ->
                            log.atWarn()
                                .addArgument(staleWorkflowId)
                                .addArgument(data.sessionId())
                                .setCause(err)
                                .log("Failed to remove stale workflow: {} for session: {}")),
                REMOVAL_CONCURRENCY,
                1)
            .then();
    final Mono<Void> cacheInvalidation =
        Mono.fromRunnable(() -> {
          log.atDebug().log(
              "Invalidating prepared workflow cache for session: {}", data.sessionId());
          preparedWorkflowCache.invalidateAll(data.sessionId());
        });
    final Mono<Void> workflowCompilation =
        data.workflows().isEmpty()
            ? Mono.<Void>empty()
                .doOnSuccess(_ ->
                    log.atDebug().log("No workflows to compile for session: {}", data.sessionId()))
            : Flux.fromIterable(data.workflows().values())
                .doOnSubscribe(_ ->
                    log.atDebug().log(
                        "Starting compilation of {} workflows for session: {}",
                        data.workflows().size(),
                        data.sessionId()))
                .flatMap(def ->
                    controlBus
                        .compileAndCacheWorkflow(data.sessionId(), def)
                        .doOnSuccess(_ ->
                            log.atDebug().log(
                                "Successfully compiled workflow: {} for session: {}",
                                def.workflowId(),
                                data.sessionId()))
                        .doOnError(err ->
                            log.atError()
                                .addArgument(def.workflowId())
                                .addArgument(data.sessionId())
                                .setCause(err)
                                .log("Failed to compile workflow: {} for session: {}")))
                .then();
    final Mono<Void> applyRest = cacheInvalidation.then(workflowCompilation);
    // One bad workflow must not replace the stored good one: prepare all of them first.
    final Mono<Void> validateAll =
        Flux.fromIterable(data.workflows().values()).concatMap(preparator::prepareWorkflow).then();
    final Mono<Void> apply =
        validateAll
            .then(Mono.defer(() -> checkDeclared(data)))
            .then(Mono.defer(() -> configService.applySessionConfig(data)))
            .doOnSubscribe(
                _ -> log.atDebug().log("Applying configuration for session: {}", data.sessionId()))
            // A workflow that could not be removed fails the apply, after the rest of it has run:
            // the
            // store
            // would otherwise differ from the declared config while the caller is told it worked.
            .then(
                Mono.defer(() ->
                    staleWorkflowCleanup
                        .onErrorResume(err -> applyRest.then(Mono.error(err)))
                        .then(applyRest)
                        // The session is stored by now: what it declares must be attached even if
                        // a later step failed, or the stored definition and the supervisors differ.
                        .onErrorResume(err ->
                            Mono.defer(() -> reconcileDeclared(data))
                                .onErrorComplete()
                                .then(Mono.<Void>error(err)))))
            .then(Mono.defer(() -> reconcileDeclared(data)))
            .doOnSuccess(_ ->
                log.atDebug().log(
                    "Configuration applied successfully for session: {}", data.sessionId()))
            .doOnError(err ->
                log.atError()
                    .addArgument(data.sessionId())
                    .setCause(err)
                    .log("Failed to apply configuration for session: {}"))
            .doFinally(_ -> {
              if (internalSessions != null) {
                internalSessions.invalidate(data.sessionId());
              }
            });
    return sessionWrite(data.sessionId(), apply);
  }

  /**
   * Delete a workflow: its definition and versions, and the compiled copy. Its run history and logs
   * stay and age out with the log retention.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param force cancel its active runs first instead of refusing
   * @return a Mono that completes when it is gone; errors with {@link NotFoundException} or {@link
   *     ActiveRunsException}
   */
  public Mono<Void> deleteWorkflow(
      @SessionId final String sessionId, final String workflowId, final boolean force) {
    final String command =
        "DeleteWorkflow(" + sessionId + ", " + workflowId + ", force=" + force + ")";
    final Mono<Void> delete =
        workflowDefinitionStore
            .find(sessionId, workflowId)
            .switchIfEmpty(
                Mono.error(
                    new NotFoundException(
                        "Workflow not found: " + workflowId + " in session " + sessionId)))
            .doFirst(() -> preparedWorkflowCache.beginDelete(sessionId, workflowId))
            .then(
                Mono.defer(
                    () -> ActiveRuns.clear(controlBus, control, sessionId, workflowId, force)))
            .then(Mono.defer(() -> workflowDefinitionStore.remove(sessionId, workflowId)))
            .doOnSuccess(_ -> preparedWorkflowCache.invalidate(sessionId, workflowId))
            .then(Mono.defer(() -> reconcileDeclared(sessionId)))
            .then(Mono.defer(() -> audited(command, sessionId + "/" + workflowId)))
            .onErrorResume(error -> auditedFailure(error, command, sessionId + "/" + workflowId))
            .doFinally(_ -> preparedWorkflowCache.endDelete(sessionId, workflowId));
    return workflowWrite(sessionId, workflowId, delete);
  }

  /**
   * Delete a session: its settings, all its workflows with their versions, and the compiled copies.
   * Run history and logs stay and age out with the log retention.
   *
   * @param sessionId the session
   * @param force cancel its active runs first instead of refusing
   * @return a Mono that completes when it is gone; errors with {@link NotFoundException} or {@link
   *     ActiveRunsException}
   */
  public Mono<Void> deleteSession(@SessionId final String sessionId, final boolean force) {
    final String command = "DeleteSession(" + sessionId + ", force=" + force + ")";
    final Mono<Void> delete =
        requireSession(sessionId)
            .doFirst(() -> preparedWorkflowCache.beginDelete(sessionId, null))
            .then(Mono.defer(() -> ActiveRuns.clear(controlBus, control, sessionId, null, force)))
            .then(Mono.defer(() -> workflowDefinitionStore.removeAll(sessionId)))
            .then(Mono.defer(() -> configService.removeSession(sessionId)))
            .then(
                Mono.defer(() ->
                    definitionSupervisors == null
                        ? Mono.empty()
                        : definitionSupervisors.forget(sessionId)))
            .then(
                Mono.defer(() ->
                    supervisors == null ? Mono.empty() : supervisors.removeForSession(sessionId)))
            .doOnSuccess(_ -> {
              preparedWorkflowCache.invalidateAll(sessionId);
              if (internalSessions != null) {
                internalSessions.invalidate(sessionId);
              }
            })
            .then(Mono.defer(() -> audited(command, sessionId)))
            .onErrorResume(error -> auditedFailure(error, command, sessionId))
            .doFinally(_ -> preparedWorkflowCache.endDelete(sessionId, null));
    return sessionWrite(sessionId, delete);
  }

  /** Records that the delete happened. */
  private Mono<Void> audited(final String command, final String target) {
    return control.recordAdminAction(command, target, true, null);
  }

  /** Records a delete that was refused or failed, then lets the error through. */
  private Mono<Void> auditedFailure(
      final Throwable error, final String command, final String target) {
    return control
        .recordAdminAction(command, target, false, error.getMessage())
        .then(Mono.error(error));
  }

  /**
   * Get all available session IDs.
   *
   * <p>Retrieves all session identifiers that have configurations stored in the system, regardless
   * of whether they are currently active or not.
   *
   * @return Flux of session IDs
   */
  public Flux<String> getSessionIds() {
    return configService.getSessionIds();
  }

  /**
   * The session ids, with or without the internal sessions.
   *
   * @param includeInternal true to list internal sessions too
   * @return the ids
   */
  public Flux<String> getSessionIds(final boolean includeInternal) {
    final InternalSessions internal = internalSessions;
    return includeInternal || internal == null
        ? getSessionIds()
        : getSessionIds().filterWhen(id -> internal.checkInternal(id).map(hidden -> !hidden));
  }

  /**
   * The sessions as a list shows them, ordered by id: one read of the store, no definitions, and
   * the internal sessions left out by their tag unless asked for.
   *
   * @param includeInternal true to list internal sessions too
   * @return the summaries, ordered by session id
   */
  public Flux<SessionSummary> getSessionSummaries(final boolean includeInternal) {
    return configService
        .summaries()
        .filter(summary ->
            includeInternal || !"true".equalsIgnoreCase(summary.tags().get(InternalSessions.TAG)));
  }

  /**
   * Get configuration for a session.
   *
   * <p>The store implementation (file or in-memory) handles retrieval from its configured backend.
   * Returns the complete session configuration including metadata and all workflows.
   *
   * @param sessionId the session identifier
   * @return Mono containing the session configuration response
   */
  public Mono<SessionConfigResponse> getSessionConfig(@SessionId final String sessionId) {
    return configService.getAllConfigs(sessionId).flatMap(this::mapToSessionConfigResponse);
  }

  private Mono<SessionConfigResponse> mapToSessionConfigResponse(final SessionSnapshot config) {
    final DefinitionSupervisors declared = definitionSupervisors;
    return (declared == null
            ? Mono.just(List.<SupervisorRef>of())
            : declared.sessionRefs(config.sessionId()))
        .map(refs ->
            new SessionConfigResponse(
                config.sessionId(),
                config.name(),
                config.description(),
                config.initiator(),
                config.tags(),
                config.projectPath(),
                config.workflows(),
                refs));
  }

  /**
   * Get all session configurations.
   *
   * <p>Retrieves full configuration for all sessions. Individual sessions that fail to load are
   * skipped with a warning; the flux completes with only successfully loaded sessions.
   *
   * @return Flux of all available session configurations
   */
  public Flux<SessionConfigResponse> getAllSessionConfigs() {
    return getSessionIds()
        .flatMap(sessionId ->
            getSessionConfig(sessionId)
                .onErrorResume(err -> {
                  log.atWarn()
                      .addKeyValue("sessionId", sessionId)
                      .setCause(err)
                      .log(
                          "Skipping unreadable session config, continuing with other"
                              + " sessions");
                  return Mono.empty();
                }));
  }

  /**
   * Get workflow for a session.
   *
   * @param sessionId the session identifier
   * @param workflowId the workflow identifier
   * @return Mono containing the workflow definition
   */
  public Mono<WorkflowDefinition> getSessionWorkflow(
      @SessionId final String sessionId, @WorkflowId final String workflowId) {
    return workflowDefinitionStore
        .find(sessionId, workflowId)
        .doOnSubscribe(
            _ -> log.atDebug().log("Fetching workflow: {} for session: {}", workflowId, sessionId))
        .doOnSuccess(workflow ->
            log.atDebug().log(
                "Retrieved workflow: {} with {} nodes and {} edges for session: {}",
                workflowId,
                workflow != null ? workflow.nodes().size() : 0,
                workflow != null ? workflow.edges().size() : 0,
                sessionId))
        .doOnError(err ->
            log.atError()
                .addArgument(workflowId)
                .addArgument(sessionId)
                .setCause(err)
                .log("Failed to retrieve workflow: {} for session: {}"));
  }

  /**
   * Get all workflow definitions for a session.
   *
   * @param sessionId the session identifier
   * @return Mono containing map of workflowId to WorkflowDefinition
   */
  public Mono<Map<String, WorkflowDefinition>> getSessionWorkflows(
      @SessionId final String sessionId) {
    return workflowDefinitionStore.findAll(sessionId);
  }

  /**
   * Get the latest execution status per workflowId for a session.
   *
   * <p>Derives status from execution history, which is sorted most-recent-first. The first match
   * per workflowId is the latest. Workflows with no execution history are absent from the returned
   * map.
   *
   * @param sessionId the session identifier
   * @return Mono containing map of workflowId to latest WorkflowExecutionSummary
   */
  public Mono<Map<String, WorkflowExecutionSummary>> getLatestExecutionStatusByWorkflow(
      @SessionId final String sessionId) {
    return controlBus
        .getHistory(sessionId)
        .map(history ->
            history.stream()
                .collect(
                    Collectors.toMap(
                        WorkflowExecutionSummary::workflowId,
                        Function.identity(),
                        (first, second) -> first)))
        .doOnSubscribe(
            _ -> log.atDebug().log("Fetching execution history for session: {}", sessionId))
        .doOnError(err ->
            log.atError()
                .addArgument(sessionId)
                .setCause(err)
                .log("Failed to retrieve execution history for session: {}"));
  }
}
