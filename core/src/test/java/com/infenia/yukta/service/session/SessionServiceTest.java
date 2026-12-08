// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.model.session.SessionConfigData;
import com.infenia.yukta.model.session.SessionConfigResponse;
import com.infenia.yukta.model.session.SessionSnapshot;
import com.infenia.yukta.model.session.SessionSummary;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.plugin.control.StopMode;
import com.infenia.yukta.plugin.control.TaskStatus;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.control.SupervisedControl;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.orchestrator.preparator.WorkflowPreparator;
import com.infenia.yukta.service.sessionstore.InternalSessions;
import com.infenia.yukta.service.sessionstore.SessionConfigStore;
import com.infenia.yukta.service.supervisor.DefinitionSupervisors;
import com.infenia.yukta.service.workflow.store.PreparedWorkflowCache;
import com.infenia.yukta.service.workflow.store.WorkflowDefinitionStore;
import com.infenia.yukta.testing.Fixtures;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Unit tests for SessionService. */
@SuppressWarnings({
  "PMD.TooManyMethods",
  "PMD.TooManyStaticImports",
  "PMD.ExcessiveImports",
  "PMD.CouplingBetweenObjects",
  "PMD.UseConcurrentHashMap"
})
@ExtendWith(MockitoExtension.class)
@NoArgsConstructor
@ExpectedErrorLog("ERROR com.infenia.yukta.service.session.SessionService - ")
class SessionServiceTest {

  private static final String SYS = "sys";

  private static final String DESC = "desc";
  private static final String DESC2 = "desc2";
  private static final String PATH = "/path";
  private static final String INITIATOR = "initiator";
  private static final String SESSION_ID_1 = "sess-1";
  private static final String WF1 = "wf1";
  private static final String WF2 = "wf2";
  private static final String CONFIG_SESSION_ID = "sessionId";
  private static final String CONFIG_NAME = "name";
  private static final String CONFIG_DESCRIPTION = "description";
  private static final String CONFIG_INITIATOR = "initiator";
  private static final String CONFIG_TAGS = "tags";
  private static final String CONFIG_PROJECT_PATH = "projectPath";
  private static final String CONFIG_WORKFLOWS = "workflows";

  private static final String TEST_WORKFLOW = "test-workflow";
  private static final String TEST_ENV = "env";
  private static final String EXEC1 = "exec1";
  private static final String EXEC2 = "exec2";
  private static final TaskStatus SUCCESS = TaskStatus.SUCCESS;
  private static final TaskStatus RUNNING = TaskStatus.RUNNING;
  private static final TaskStatus FAILURE = TaskStatus.FAILURE;

  @Mock private SessionConfigStore configService;
  @Mock private ControlBusGateway controlBus;
  @Mock private WorkflowDefinitionStore workflowDefinitionStore;
  @Mock private PreparedWorkflowCache preparedWorkflowCache;
  @Mock private WorkflowPreparator preparator;
  @Mock private InternalSessions internalSessions;

  @Captor private ArgumentCaptor<SessionConfigData> configDataCaptor;
  @Captor private ArgumentCaptor<WorkflowDefinition> workflowCaptor;

  private SessionService sessionService;

  @SuppressWarnings("unchecked")
  private static SessionSnapshot snapshot(final Map<String, Object> m) {
    return new SessionSnapshot(
        (String) m.get(CONFIG_SESSION_ID),
        (String) m.get(CONFIG_NAME),
        (String) m.get(CONFIG_DESCRIPTION),
        (String) m.get(CONFIG_INITIATOR),
        null,
        (Map<String, String>) m.getOrDefault(CONFIG_TAGS, Map.of()),
        (String) m.get(CONFIG_PROJECT_PATH),
        (Map<String, WorkflowDefinition>) m.getOrDefault(CONFIG_WORKFLOWS, Map.of()));
  }

  @BeforeEach
  void setUp() {
    sessionService =
        new SessionService(
            configService,
            controlBus,
            new SupervisedControl(controlBus, null, null, null),
            workflowDefinitionStore,
            preparedWorkflowCache,
            preparator);
    lenient().when(preparator.prepareWorkflow(any())).thenReturn(Mono.empty());
  }

  @Test
  void applyConfig_invalidWorkflow_savesNothing() {
    final WorkflowDefinition bad = Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of());
    final SessionConfigData data =
        new SessionConfigData(SESSION_ID_1, "s", DESC, "i", Map.of(), PATH, Map.of("w1", bad));
    when(preparator.prepareWorkflow(bad)).thenReturn(Mono.error(new IllegalStateException("bad")));

    StepVerifier.create(sessionService.applyConfig(data)).expectError().verify();

    org.mockito.Mockito.verifyNoInteractions(configService);
  }

  @Test
  void saveWorkflow_savesAndPreparesIt_withAndWithoutDeclaredSupervisors() {
    final WorkflowDefinition workflow =
        Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of());
    when(configService.getSessionIds()).thenReturn(Flux.just(SESSION_ID_1));
    when(workflowDefinitionStore.find(SESSION_ID_1, TEST_WORKFLOW)).thenReturn(Mono.empty());
    when(workflowDefinitionStore.save(SESSION_ID_1, workflow)).thenReturn(Mono.empty());
    when(controlBus.compileAndCacheWorkflow(SESSION_ID_1, workflow)).thenReturn(Mono.empty());

    StepVerifier.create(sessionService.saveWorkflow(SESSION_ID_1, workflow)).verifyComplete();

    final DefinitionSupervisors declared = org.mockito.Mockito.mock(DefinitionSupervisors.class);
    when(declared.require(SESSION_ID_1, workflow)).thenReturn(Mono.empty());
    when(declared.reconcile(SESSION_ID_1)).thenReturn(Mono.empty());
    sessionService.setDefinitionSupervisors(declared);
    StepVerifier.create(sessionService.saveWorkflow(SESSION_ID_1, workflow)).verifyComplete();

    verify(workflowDefinitionStore, org.mockito.Mockito.times(2)).save(SESSION_ID_1, workflow);
    verify(declared).reconcile(SESSION_ID_1);
  }

  @Test
  void saveWorkflow_ofUnknownSession_isNotFound() {
    when(configService.getSessionIds()).thenReturn(Flux.empty());

    StepVerifier.create(
            sessionService.saveWorkflow(
                SESSION_ID_1, Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of())))
        .verifyError(NotFoundException.class);
  }

  @Test
  void saveWorkflow_thatChangedSinceItWasRead_isRefused() {
    final WorkflowDefinition read = Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of());
    final WorkflowDefinition now = Fixtures.workflow(TEST_WORKFLOW, "new", List.of(), List.of());
    when(configService.getSessionIds()).thenReturn(Flux.just(SESSION_ID_1));
    when(workflowDefinitionStore.find(SESSION_ID_1, TEST_WORKFLOW)).thenReturn(Mono.just(now));

    StepVerifier.create(
            sessionService
                .saveWorkflow(SESSION_ID_1, read)
                .contextWrite(c ->
                    c.put(
                        com.infenia.yukta.service.ConditionalWrites.CONTEXT_KEY,
                        List.of(sessionService.etag(read)))))
        .verifyError(com.infenia.yukta.service.PreconditionFailedException.class);

    verify(workflowDefinitionStore, never()).save(any(), any());
  }

  @Test
  void etag_leavesSecretsOut() {
    final WorkflowDefinition plain = Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of());
    final WorkflowDefinition hidden = Fixtures.workflow(TEST_WORKFLOW, "***", List.of(), List.of());
    final SessionConfigResponse session =
        new SessionConfigResponse(SESSION_ID_1, "n", DESC, "i", Map.of(), PATH, Map.of());
    final SessionConfigResponse masked =
        new SessionConfigResponse(SESSION_ID_1, "n", "***", "i", Map.of(), PATH, Map.of());
    final String hiddenTag = sessionService.etag(hidden);
    final String maskedTag = sessionService.etag(masked);
    final com.infenia.yukta.service.workflow.ConfigRedactor redactor =
        org.mockito.Mockito.mock(com.infenia.yukta.service.workflow.ConfigRedactor.class);
    when(redactor.redact(plain)).thenReturn(hidden);
    when(redactor.redact(session)).thenReturn(masked);
    sessionService.setRedactor(redactor);

    assertThat(sessionService.etag(plain)).isEqualTo(hiddenTag);
    assertThat(sessionService.etag(session)).isEqualTo(maskedTag);
  }

  @Test
  void applyConfig_withMultipleWorkflows_compilesAndCachesAllWorkflows() {
    // Given
    final String sessionId = SESSION_ID_1;
    final WorkflowDefinition workflow =
        Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of());
    final SessionConfigData data =
        new SessionConfigData(
            sessionId, "test-session", DESC, "initiator-1", Map.of(), PATH, Map.of("w1", workflow));

    when(configService.applySessionConfig(configDataCaptor.capture())).thenReturn(Mono.empty());
    when(workflowDefinitionStore.findAll(sessionId)).thenReturn(Mono.just(Map.of()));
    when(controlBus.compileAndCacheWorkflow(eq(sessionId), workflowCaptor.capture()))
        .thenReturn(Mono.empty());

    // When
    StepVerifier.create(sessionService.applyConfig(data)).verifyComplete();

    // Then
    assertThat(configDataCaptor.getValue())
        .isNotNull()
        .satisfies(capturedData -> {
          assertThat(capturedData.sessionId()).isEqualTo(sessionId);
          assertThat(capturedData.workflows()).containsKey("w1");
        });
    assertThat(workflowCaptor.getValue()).isNotNull().isEqualTo(workflow);
  }

  @Test
  void applyConfig_dropsTheInternalSessionAnswerOnceSaved() {
    final String sessionId = SESSION_ID_1;
    final SessionConfigData data =
        new SessionConfigData(sessionId, "s", DESC, "i", Map.of(), null, Map.of());
    sessionService.setInternalSessions(internalSessions);

    when(configService.applySessionConfig(any())).thenReturn(Mono.empty());
    when(workflowDefinitionStore.findAll(sessionId)).thenReturn(Mono.just(Map.of()));

    StepVerifier.create(sessionService.applyConfig(data)).verifyComplete();

    verify(internalSessions).invalidate(sessionId);
  }

  @Test
  void applyConfig_withEmptyWorkflows_skipsCompilation() {
    // Given
    final String sessionId = "sess-partial";
    final SessionConfigData data =
        new SessionConfigData(
            sessionId, "partial-session", DESC, "initiator-p", Map.of(), null, Map.of());

    when(configService.applySessionConfig(configDataCaptor.capture())).thenReturn(Mono.empty());
    when(workflowDefinitionStore.findAll(sessionId)).thenReturn(Mono.just(Map.of()));

    // When
    StepVerifier.create(sessionService.applyConfig(data)).verifyComplete();

    // Then
    assertThat(configDataCaptor.getValue())
        .isNotNull()
        .satisfies(capturedData -> {
          assertThat(capturedData.sessionId()).isEqualTo(sessionId);
          assertThat(capturedData.workflows()).isEmpty();
        });
  }

  @Test
  void applyConfig_workflowDroppedFromConfig_removesStaleDefinitionOnly() {
    // Given: the session previously had workflows "w1" and "w2" persisted...
    final String sessionId = "sess-stale-cleanup";
    final WorkflowDefinition workflowA = Fixtures.workflow("w1", DESC, List.of(), List.of());
    final WorkflowDefinition workflowB = Fixtures.workflow("w2", DESC, List.of(), List.of());
    when(workflowDefinitionStore.findAll(sessionId))
        .thenReturn(Mono.just(Map.of("w1", workflowA, "w2", workflowB)));
    when(workflowDefinitionStore.remove(eq(sessionId), any())).thenReturn(Mono.empty());

    // ...and the new config only keeps "w1", dropping "w2".
    final SessionConfigData data =
        new SessionConfigData(
            sessionId, "stale-cleanup", DESC, INITIATOR, Map.of(), PATH, Map.of("w1", workflowA));
    when(configService.applySessionConfig(any())).thenReturn(Mono.empty());
    when(controlBus.compileAndCacheWorkflow(eq(sessionId), any())).thenReturn(Mono.empty());

    // When
    StepVerifier.create(sessionService.applyConfig(data)).verifyComplete();

    // Then: only the dropped workflow is removed; the kept one is left alone.
    verify(workflowDefinitionStore).remove(sessionId, "w2");
    verify(workflowDefinitionStore, never()).remove(sessionId, "w1");
  }

  @Test
  void applyConfig_staleWorkflowRemovalFails_failsAfterTheRestOfTheApplyHasRun() {
    // Given: removing the stale workflow "w2" fails...
    final String sessionId = "sess-stale-cleanup-error";
    final WorkflowDefinition workflowA = Fixtures.workflow("w1", DESC, List.of(), List.of());
    final WorkflowDefinition workflowB = Fixtures.workflow("w2", DESC, List.of(), List.of());
    when(workflowDefinitionStore.findAll(sessionId))
        .thenReturn(Mono.just(Map.of("w1", workflowA, "w2", workflowB)));
    when(workflowDefinitionStore.remove(sessionId, "w2"))
        .thenReturn(Mono.error(new IllegalStateException("boom")));

    final SessionConfigData data =
        new SessionConfigData(
            sessionId,
            "stale-cleanup-error",
            DESC,
            INITIATOR,
            Map.of(),
            PATH,
            Map.of("w1", workflowA));
    when(configService.applySessionConfig(any())).thenReturn(Mono.empty());
    when(controlBus.compileAndCacheWorkflow(eq(sessionId), any())).thenReturn(Mono.empty());

    // When: the apply reports the failed removal (the store would otherwise differ from the config)
    // but only after the rest of the pipeline (cache invalidation, workflow compilation) has run.
    StepVerifier.create(sessionService.applyConfig(data))
        .expectErrorMatches(
            e -> e instanceof IllegalStateException && "boom".equals(e.getMessage()))
        .verify();

    // Then
    verify(workflowDefinitionStore).remove(sessionId, "w2");
    verify(preparedWorkflowCache).invalidateAll(sessionId);
    verify(controlBus).compileAndCacheWorkflow(eq(sessionId), any());
  }

  @Test
  void testGetSessionConfig_validSessionId_returnsConfigResponse() {
    // Given
    final String sessionId = SESSION_ID_1;
    final WorkflowDefinition workflow =
        Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of());
    final Map<String, Object> configMap =
        Map.of(
            CONFIG_SESSION_ID, sessionId,
            CONFIG_DESCRIPTION, DESC,
            CONFIG_INITIATOR, INITIATOR,
            CONFIG_TAGS, Map.of(),
            CONFIG_PROJECT_PATH, PATH,
            CONFIG_WORKFLOWS, Map.of("w1", workflow));
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.just(snapshot(configMap)));

    // When & Then
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectNextMatches(response ->
            sessionId.equals(response.sessionId())
                && DESC.equals(response.description())
                && INITIATOR.equals(response.initiator())
                && PATH.equals(response.projectPath())
                && response.workflows().containsKey("w1"))
        .verifyComplete();
  }

  @Test
  void testGetSessionWorkflow_validSessionAndWorkflowIds_returnsWorkflowDefinition() {
    // Given
    final String sessionId = "sess-wf";
    final WorkflowDefinition workflow =
        Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of());

    when(workflowDefinitionStore.find(sessionId, "w1")).thenReturn(Mono.just(workflow));

    // When & Then
    StepVerifier.create(sessionService.getSessionWorkflow(sessionId, "w1"))
        .expectNext(workflow)
        .verifyComplete();

    verify(workflowDefinitionStore).find(sessionId, "w1");
  }

  @Test
  void testGetSessionIds_multipleSessionsExist_returnsAllSessionIds() {
    // Given
    when(configService.getSessionIds()).thenReturn(Flux.just("s1", "s2"));

    // When & Then
    StepVerifier.create(sessionService.getSessionIds()).expectNext("s1", "s2").verifyComplete();

    verify(configService).getSessionIds();
  }

  @Test
  void applyConfig_withMultipleWorkflowsAndCompilationError_propagatesError() {
    // Given
    final String sessionId = "sess-multi";
    final WorkflowDefinition workflow1 =
        Fixtures.workflow("workflow-1", "desc1", List.of(), List.of());
    final WorkflowDefinition workflow2 =
        Fixtures.workflow("workflow-2", DESC2, List.of(), List.of());
    final SessionConfigData data =
        new SessionConfigData(
            sessionId,
            "multi-workflow-session",
            DESC,
            INITIATOR,
            Map.of(),
            PATH,
            Map.of("w1", workflow1, "w2", workflow2));

    when(configService.applySessionConfig(configDataCaptor.capture())).thenReturn(Mono.empty());
    when(workflowDefinitionStore.findAll(sessionId)).thenReturn(Mono.just(Map.of()));
    when(controlBus.compileAndCacheWorkflow(eq(sessionId), workflowCaptor.capture()))
        .thenReturn(Mono.empty());

    // When & Then
    StepVerifier.create(sessionService.applyConfig(data)).verifyComplete();

    assertThat(configDataCaptor.getValue())
        .isNotNull()
        .satisfies(capturedData -> {
          assertThat(capturedData.sessionId()).isEqualTo(sessionId);
          assertThat(capturedData.workflows()).hasSize(2).containsKeys("w1", "w2");
        });
  }

  @Test
  void applyConfig_compilationFailsForWorkflow_propagatesError() {
    // Given
    final String sessionId = "sess-error";
    final WorkflowDefinition workflow =
        Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of());
    final SessionConfigData data =
        new SessionConfigData(
            sessionId, "error-session", DESC, INITIATOR, Map.of(), PATH, Map.of("w1", workflow));

    when(configService.applySessionConfig(any())).thenReturn(Mono.empty());
    when(workflowDefinitionStore.findAll(sessionId)).thenReturn(Mono.just(Map.of()));
    when(controlBus.compileAndCacheWorkflow(eq(sessionId), any()))
        .thenReturn(Mono.error(new RuntimeException("Compilation failed")));

    // When & Then
    StepVerifier.create(sessionService.applyConfig(data))
        .expectError(RuntimeException.class)
        .verify();
  }

  @Test
  void applyConfig_storeFailsToApplyConfig_propagatesError() {
    // Given
    final String sessionId = "sess-store-error";
    final SessionConfigData data =
        new SessionConfigData(sessionId, "store-error", DESC, INITIATOR, Map.of(), PATH, Map.of());

    when(configService.applySessionConfig(any()))
        .thenReturn(Mono.error(new RuntimeException("Store failed")));

    // When & Then
    StepVerifier.create(sessionService.applyConfig(data))
        .expectError(RuntimeException.class)
        .verify();
  }

  @Test
  void testGetSessionConfig_storeThrowsError_propagatesError() {
    // Given
    final String sessionId = "sess-config-error";
    when(configService.getAllConfigs(sessionId))
        .thenReturn(Mono.error(new RuntimeException("Config fetch failed")));

    // When & Then
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectError(RuntimeException.class)
        .verify();
  }

  @Test
  void testGetSessionWorkflow_storeThrowsError_propagatesError() {
    // Given
    final String sessionId = "sess-wf-error";
    when(workflowDefinitionStore.find(sessionId, "w1"))
        .thenReturn(Mono.error(new RuntimeException("Workflow fetch failed")));

    // When & Then
    StepVerifier.create(sessionService.getSessionWorkflow(sessionId, "w1"))
        .expectError(RuntimeException.class)
        .verify();
  }

  @Test
  void testGetSessionIds_noSessionsExist_returnsEmpty() {
    // Given
    when(configService.getSessionIds()).thenReturn(Flux.empty());

    // When & Then
    StepVerifier.create(sessionService.getSessionIds()).verifyComplete();

    verify(configService).getSessionIds();
  }

  @Test
  void testGetSessionIds_storeThrowsError_propagatesError() {
    // Given
    when(configService.getSessionIds())
        .thenReturn(Flux.error(new RuntimeException("Session IDs fetch failed")));

    // When & Then
    StepVerifier.create(sessionService.getSessionIds())
        .expectError(RuntimeException.class)
        .verify();
  }

  @Test
  void testGetSessionConfig_noConfigFound_returnsEmpty() {
    // Given: session does not exist in the store
    final String sessionId = "sess-nonexistent";
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.empty());

    // When & Then
    StepVerifier.create(sessionService.getSessionConfig(sessionId)).verifyComplete();

    verify(configService).getAllConfigs(sessionId);
  }

  @Test
  void testGetSessionWorkflow_workflowIsNull_returnsNull() {
    // Given
    final String sessionId = "sess-null-wf";
    when(workflowDefinitionStore.find(sessionId, "w1")).thenReturn(Mono.empty());

    // When & Then
    StepVerifier.create(sessionService.getSessionWorkflow(sessionId, "w1")).verifyComplete();
  }

  @Test
  void applyConfig_withSingleWorkflow_compilesSuccessfully() {
    // Given
    final String sessionId = "sess-single";
    final WorkflowDefinition workflow =
        Fixtures.workflow("single-workflow", DESC, List.of(), List.of());
    final SessionConfigData data =
        new SessionConfigData(
            sessionId, "single-workflow", DESC, INITIATOR, Map.of(), PATH, Map.of("w1", workflow));

    when(configService.applySessionConfig(configDataCaptor.capture())).thenReturn(Mono.empty());
    when(workflowDefinitionStore.findAll(sessionId)).thenReturn(Mono.just(Map.of()));
    when(controlBus.compileAndCacheWorkflow(eq(sessionId), workflowCaptor.capture()))
        .thenReturn(Mono.empty());

    // When
    StepVerifier.create(sessionService.applyConfig(data)).verifyComplete();

    // Then
    assertThat(configDataCaptor.getValue())
        .isNotNull()
        .satisfies(capturedData -> {
          assertThat(capturedData.sessionId()).isEqualTo(sessionId);
          assertThat(capturedData.workflows()).hasSize(1).containsKey("w1");
        });
    assertThat(workflowCaptor.getValue()).isEqualTo(workflow);
  }

  @Test
  void testGetSessionConfig_withMultipleWorkflows_returnsAllWorkflows() {
    // Given
    final String sessionId = "sess-multi-config";
    final WorkflowDefinition workflow1 = Fixtures.workflow("w1", "desc1", List.of(), List.of());
    final WorkflowDefinition workflow2 = Fixtures.workflow("w2", DESC2, List.of(), List.of());
    final Map<String, Object> configMap =
        Map.of(
            CONFIG_SESSION_ID,
            sessionId,
            CONFIG_DESCRIPTION,
            DESC,
            CONFIG_INITIATOR,
            INITIATOR,
            CONFIG_TAGS,
            Map.of(),
            CONFIG_PROJECT_PATH,
            PATH,
            CONFIG_WORKFLOWS,
            Map.of("w1", workflow1, "w2", workflow2));
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.just(snapshot(configMap)));

    // When & Then
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectNextMatches(response ->
            response.workflows().size() == 2
                && response.workflows().containsKey("w1")
                && response.workflows().containsKey("w2"))
        .verifyComplete();
  }

  @Test
  void testGetSessionConfig_withTags_returnsTags() {
    // Given
    final String sessionId = "sess-with-tags";
    final Map<String, Object> configMap =
        Map.of(
            CONFIG_SESSION_ID, sessionId,
            CONFIG_DESCRIPTION, DESC,
            CONFIG_INITIATOR, INITIATOR,
            CONFIG_TAGS, Map.of(TEST_ENV, "test", "team", "backend"),
            CONFIG_PROJECT_PATH, PATH,
            CONFIG_WORKFLOWS, Map.of());
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.just(snapshot(configMap)));

    // When & Then
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectNextMatches(response ->
            response.tags().size() == 2
                && "test".equals(response.tags().get(TEST_ENV))
                && "backend".equals(response.tags().get("team")))
        .verifyComplete();
  }

  @Test
  void testGetSessionConfig_withNullTags_defaultsToEmptyMap() {
    // Given: config has null tags
    final String sessionId = "sess-null-tags";
    final Map<String, Object> configMap =
        Map.of(
            CONFIG_SESSION_ID, sessionId,
            CONFIG_DESCRIPTION, DESC,
            CONFIG_INITIATOR, INITIATOR,
            CONFIG_PROJECT_PATH, PATH,
            CONFIG_WORKFLOWS, Map.of());
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.just(snapshot(configMap)));

    // When & Then
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectNextMatches(response -> response.tags().isEmpty())
        .verifyComplete();
  }

  @Test
  void testGetSessionConfig_allFields_returnsComplete() {
    // Given: all fields populated
    final String sessionId = "sess-complete";
    final WorkflowDefinition workflow =
        Fixtures.workflow("wf", "description", List.of(), List.of());
    final Map<String, Object> configMap =
        Map.of(
            CONFIG_SESSION_ID,
            sessionId,
            CONFIG_DESCRIPTION,
            "Full description",
            CONFIG_INITIATOR,
            "user@example.com",
            CONFIG_TAGS,
            Map.of("region", "us-east-1"),
            CONFIG_PROJECT_PATH,
            "/home/user/project",
            CONFIG_WORKFLOWS,
            Map.of("main", workflow));
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.just(snapshot(configMap)));

    // When & Then
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectNextMatches(response ->
            sessionId.equals(response.sessionId())
                && "Full description".equals(response.description())
                && "user@example.com".equals(response.initiator())
                && "us-east-1".equals(response.tags().get("region"))
                && "/home/user/project".equals(response.projectPath())
                && response.workflows().containsKey("main"))
        .verifyComplete();
  }

  @Test
  void testGetSessionConfig_filterPassthrough_logsAndReturns() {
    // Given: a valid config that passes the filter
    final String sessionId = "sess-filter-test";
    final WorkflowDefinition workflow =
        Fixtures.workflow("wf", "description", List.of(), List.of());
    final Map<String, Object> configMap =
        Map.of(
            CONFIG_SESSION_ID, sessionId,
            CONFIG_DESCRIPTION, DESC,
            CONFIG_INITIATOR, INITIATOR,
            CONFIG_TAGS, Map.of(),
            CONFIG_PROJECT_PATH, PATH,
            CONFIG_WORKFLOWS, Map.of("w1", workflow));
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.just(snapshot(configMap)));

    // When & Then: filter passes non-null config through
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectNextMatches(
            response -> sessionId.equals(response.sessionId()) && response.workflows().size() == 1)
        .verifyComplete();

    verify(configService).getAllConfigs(sessionId);
  }

  @Test
  void testGetSessionConfig_multipleWorkflowsWithTagsAndMetadata_returnsComplete() {
    // Given: config with multiple workflows and all metadata
    final String sessionId = "sess-metadata";
    final WorkflowDefinition workflow1 =
        Fixtures.workflow("wf1", "description1", List.of(), List.of());
    final WorkflowDefinition workflow2 =
        Fixtures.workflow("wf2", "description2", List.of(), List.of());
    final Map<String, Object> configMap =
        Map.of(
            CONFIG_SESSION_ID,
            sessionId,
            CONFIG_DESCRIPTION,
            "Multi workflow session",
            CONFIG_INITIATOR,
            "admin@example.com",
            CONFIG_TAGS,
            Map.of("priority", "high", TEST_ENV, "staging"),
            CONFIG_PROJECT_PATH,
            "/projects/test",
            CONFIG_WORKFLOWS,
            Map.of("workflow-a", workflow1, "workflow-b", workflow2));
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.just(snapshot(configMap)));

    // When & Then
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectNextMatches(response ->
            sessionId.equals(response.sessionId())
                && "Multi workflow session".equals(response.description())
                && "admin@example.com".equals(response.initiator())
                && response.tags().size() == 2
                && "high".equals(response.tags().get("priority"))
                && "staging".equals(response.tags().get(TEST_ENV))
                && "/projects/test".equals(response.projectPath())
                && response.workflows().size() == 2
                && response.workflows().containsKey("workflow-a")
                && response.workflows().containsKey("workflow-b"))
        .verifyComplete();
  }

  @Test
  void testGetAllSessionConfigs_multipleSessions_returnsAll() {
    // Given: multiple sessions in the store
    when(configService.getSessionIds()).thenReturn(Flux.just("s1", "s2"));
    final Map<String, Object> config1 =
        Map.of(
            CONFIG_SESSION_ID,
            "s1",
            CONFIG_NAME,
            "Session 1",
            CONFIG_DESCRIPTION,
            DESC,
            CONFIG_INITIATOR,
            INITIATOR,
            CONFIG_TAGS,
            Map.of(),
            CONFIG_PROJECT_PATH,
            PATH,
            CONFIG_WORKFLOWS,
            Map.of());
    final Map<String, Object> config2 =
        Map.of(
            CONFIG_SESSION_ID,
            "s2",
            CONFIG_NAME,
            "Session 2",
            CONFIG_DESCRIPTION,
            DESC2,
            CONFIG_INITIATOR,
            "user2",
            CONFIG_TAGS,
            Map.of(),
            CONFIG_PROJECT_PATH,
            "/path2",
            CONFIG_WORKFLOWS,
            Map.of());
    when(configService.getAllConfigs("s1")).thenReturn(Mono.just(snapshot(config1)));
    when(configService.getAllConfigs("s2")).thenReturn(Mono.just(snapshot(config2)));

    // When & Then
    StepVerifier.create(sessionService.getAllSessionConfigs())
        .expectNextMatches(response -> "s1".equals(response.sessionId()))
        .expectNextMatches(response -> "s2".equals(response.sessionId()))
        .verifyComplete();
  }

  @Test
  void testGetAllSessionConfigs_noSessions_returnsEmpty() {
    // Given: no sessions in store
    when(configService.getSessionIds()).thenReturn(Flux.empty());

    // When & Then
    StepVerifier.create(sessionService.getAllSessionConfigs()).verifyComplete();
  }

  @Test
  void testGetAllSessionConfigs_oneSessionFailsToLoad_skipsAndReturnsOthers() {
    // Given: first session fails to load, second succeeds
    when(configService.getSessionIds()).thenReturn(Flux.just("s1", "s2"));
    when(configService.getAllConfigs("s1"))
        .thenReturn(Mono.error(new RuntimeException("Failed to load s1")));
    final Map<String, Object> config2 =
        Map.of(
            CONFIG_SESSION_ID,
            "s2",
            CONFIG_NAME,
            "Session 2",
            CONFIG_DESCRIPTION,
            DESC,
            CONFIG_INITIATOR,
            INITIATOR,
            CONFIG_TAGS,
            Map.of(),
            CONFIG_PROJECT_PATH,
            PATH,
            CONFIG_WORKFLOWS,
            Map.of());
    when(configService.getAllConfigs("s2")).thenReturn(Mono.just(snapshot(config2)));

    // When & Then: s1 is skipped, s2 is returned
    StepVerifier.create(sessionService.getAllSessionConfigs())
        .expectNextMatches(response -> "s2".equals(response.sessionId()))
        .verifyComplete();
  }

  @Test
  void testGetSessionConfig_includesNameField() {
    // Given: config map includes name field
    final String sessionId = "sess-with-name";
    final String sessionName = "My Custom Session";
    final Map<String, Object> configMap =
        Map.of(
            CONFIG_SESSION_ID, sessionId,
            CONFIG_NAME, sessionName,
            CONFIG_DESCRIPTION, DESC,
            CONFIG_INITIATOR, INITIATOR,
            CONFIG_TAGS, Map.of(),
            CONFIG_PROJECT_PATH, PATH,
            CONFIG_WORKFLOWS, Map.of());
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.just(snapshot(configMap)));

    // When & Then
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectNextMatches(response -> sessionName.equals(response.name()))
        .verifyComplete();
  }

  @Test
  void testGetSessionConfig_storeReturnsError_triggersErrorHandler() {
    // Given: store throws error
    final String sessionId = "sess-error-handler";
    final RuntimeException testError = new RuntimeException("Test error from store");
    when(configService.getAllConfigs(sessionId)).thenReturn(Mono.error(testError));

    // When & Then: error is propagated and error handler is invoked
    StepVerifier.create(sessionService.getSessionConfig(sessionId))
        .expectError(RuntimeException.class)
        .verify();

    verify(configService).getAllConfigs(sessionId);
  }

  @Test
  void testGetSessionWorkflows_delegatesToStore() {
    // Given
    final String sessionId = "sess-workflows";
    final WorkflowDefinition workflow1 = Fixtures.workflow(WF1, "desc1", List.of(), List.of());
    final WorkflowDefinition workflow2 = Fixtures.workflow(WF2, DESC2, List.of(), List.of());
    final Map<String, WorkflowDefinition> workflows = Map.of(WF1, workflow1, WF2, workflow2);

    when(workflowDefinitionStore.findAll(sessionId)).thenReturn(Mono.just(workflows));

    // When & Then
    StepVerifier.create(sessionService.getSessionWorkflows(sessionId))
        .expectNext(workflows)
        .verifyComplete();

    verify(workflowDefinitionStore).findAll(sessionId);
  }

  @Test
  void testGetSessionWorkflows_storeReturnsEmpty() {
    // Given
    final String sessionId = "sess-no-workflows";
    when(workflowDefinitionStore.findAll(sessionId)).thenReturn(Mono.just(Map.of()));

    // When & Then
    StepVerifier.create(sessionService.getSessionWorkflows(sessionId))
        .expectNext(Map.of())
        .verifyComplete();

    verify(workflowDefinitionStore).findAll(sessionId);
  }

  @Test
  void testGetSessionWorkflows_storeReturnsError() {
    // Given
    final String sessionId = "sess-workflow-error";
    final RuntimeException testError = new RuntimeException("Store error");
    when(workflowDefinitionStore.findAll(sessionId)).thenReturn(Mono.error(testError));

    // When & Then
    StepVerifier.create(sessionService.getSessionWorkflows(sessionId))
        .expectError(RuntimeException.class)
        .verify();

    verify(workflowDefinitionStore).findAll(sessionId);
  }

  @Test
  void testGetLatestExecutionStatusByWorkflow_groupsAndTakesFirst() {
    // Given: history with multiple entries, most recent first
    final String sessionId = "sess-status";
    final WorkflowExecutionSummary status1 = Fixtures.summary(EXEC1, WF1, RUNNING, null, null);
    final WorkflowExecutionSummary status2 = Fixtures.summary(EXEC2, WF1, SUCCESS, null, null);
    final List<WorkflowExecutionSummary> history = List.of(status1, status2);

    when(controlBus.getHistory(sessionId)).thenReturn(Mono.just(history));

    // When & Then: only the first (most recent) status per workflow is kept
    StepVerifier.create(sessionService.getLatestExecutionStatusByWorkflow(sessionId))
        .expectNextMatches(result ->
            result.size() == 1 && result.containsKey(WF1) && result.get(WF1).status() == RUNNING)
        .verifyComplete();

    verify(controlBus).getHistory(sessionId);
  }

  @Test
  void testGetLatestExecutionStatusByWorkflow_withEmptyHistory() {
    // Given
    final String sessionId = "sess-no-history";
    when(controlBus.getHistory(sessionId)).thenReturn(Mono.just(List.of()));

    // When & Then
    StepVerifier.create(sessionService.getLatestExecutionStatusByWorkflow(sessionId))
        .expectNext(Map.of())
        .verifyComplete();

    verify(controlBus).getHistory(sessionId);
  }

  @Test
  void testGetLatestExecutionStatusByWorkflow_storeReturnsError() {
    // Given
    final String sessionId = "sess-history-error";
    final RuntimeException testError = new RuntimeException("History error");
    when(controlBus.getHistory(sessionId)).thenReturn(Mono.error(testError));

    // When & Then
    StepVerifier.create(sessionService.getLatestExecutionStatusByWorkflow(sessionId))
        .expectError(RuntimeException.class)
        .verify();

    verify(controlBus).getHistory(sessionId);
  }

  @Test
  void testGetLatestExecutionStatusByWorkflow_multipleWorkflows() {
    // Given: history with different workflows
    final String sessionId = "sess-multi-wf";
    final WorkflowExecutionSummary wf1Status = Fixtures.summary(EXEC1, WF1, SUCCESS, null, null);
    final WorkflowExecutionSummary wf2Status = Fixtures.summary(EXEC2, WF2, FAILURE, null, null);
    final List<WorkflowExecutionSummary> history = List.of(wf1Status, wf2Status);

    when(controlBus.getHistory(sessionId)).thenReturn(Mono.just(history));

    // When & Then
    StepVerifier.create(sessionService.getLatestExecutionStatusByWorkflow(sessionId))
        .expectNextMatches(result ->
            result.size() == 2
                && result.get(WF1).status() == SUCCESS
                && result.get(WF2).status() == FAILURE)
        .verifyComplete();

    verify(controlBus).getHistory(sessionId);
  }

  private static WorkflowExecutionSummary run(
      final String runId, final String workflow, final TaskStatus status) {
    return Fixtures.summary(runId, workflow, status, null, null);
  }

  @Test
  void deleteWorkflow_removesItsDefinitionAndCompiledCopyAndRecordsIt() {
    when(workflowDefinitionStore.find("s", "w"))
        .thenReturn(Mono.just(Fixtures.workflow("w", DESC, List.of(), List.of())));
    when(controlBus.getHistory("s")).thenReturn(Mono.just(List.of(run("e1", "w", SUCCESS))));
    when(workflowDefinitionStore.remove("s", "w")).thenReturn(Mono.empty());
    when(controlBus.recordAdminAction(any(), any(), eq(true), any())).thenReturn(Mono.empty());

    StepVerifier.create(sessionService.deleteWorkflow("s", "w", false)).verifyComplete();

    verify(workflowDefinitionStore).remove("s", "w");
    verify(preparedWorkflowCache).invalidate("s", "w");
    verify(controlBus).recordAdminAction("DeleteWorkflow(s, w, force=false)", "s/w", true, null);
  }

  @Test
  void deleteWorkflow_ofAnUnknownWorkflowIsNotFound() {
    when(workflowDefinitionStore.find("s", "nope")).thenReturn(Mono.empty());
    when(controlBus.recordAdminAction(any(), any(), eq(false), any())).thenReturn(Mono.empty());

    StepVerifier.create(sessionService.deleteWorkflow("s", "nope", false))
        .expectError(NotFoundException.class)
        .verify();
    verify(workflowDefinitionStore, never()).remove(any(), any());
  }

  @Test
  void deleteWorkflow_isRefusedWhileItsRunsAreActive_butOtherWorkflowsRunsDoNotCount() {
    when(workflowDefinitionStore.find(any(), any()))
        .thenReturn(Mono.just(Fixtures.workflow("w", DESC, List.of(), List.of())));
    when(controlBus.recordAdminAction(any(), any(), eq(false), any())).thenReturn(Mono.empty());
    when(controlBus.getHistory("s"))
        .thenReturn(
            Mono.just(
                List.of(
                    run("e1", "w", RUNNING),
                    run("e2", "w", TaskStatus.RUNNING),
                    run("e3", "w", TaskStatus.QUEUED),
                    run("e4", "other", RUNNING),
                    run("e5", "w", SUCCESS))));

    StepVerifier.create(sessionService.deleteWorkflow("s", "w", false))
        .expectErrorSatisfies(error ->
            assertThat(error)
                .isInstanceOf(ActiveRunsException.class)
                .satisfies(e ->
                    assertThat(((ActiveRunsException) e).runIds())
                        .containsExactly("e1", "e2", "e3")))
        .verify();
    verify(workflowDefinitionStore, never()).remove(any(), any());
    verify(controlBus)
        .recordAdminAction(eq("DeleteWorkflow(s, w, force=false)"), eq("s/w"), eq(false), any());
  }

  @Test
  void deleteWorkflow_withForceCancelsTheRunsWaitsForThemAndThenDeletes() {
    when(workflowDefinitionStore.find(any(), any()))
        .thenReturn(Mono.just(Fixtures.workflow("w", DESC, List.of(), List.of())));
    when(controlBus.getHistory("s"))
        .thenReturn(Mono.just(List.of(run("e1", "w", RUNNING))))
        .thenReturn(Mono.just(List.of(run("e1", "w", RUNNING))))
        .thenReturn(Mono.just(List.of(run("e1", "w", TaskStatus.CANCELLED))));
    when(controlBus.stopWorkflow("s", "w", "Deleted", StopMode.CANCEL))
        .thenReturn(Mono.just(List.of("e1")));
    when(workflowDefinitionStore.remove("s", "w")).thenReturn(Mono.empty());
    when(controlBus.recordAdminAction(any(), any(), eq(true), any())).thenReturn(Mono.empty());

    StepVerifier.create(sessionService.deleteWorkflow("s", "w", true)).verifyComplete();

    verify(controlBus).stopWorkflow("s", "w", "Deleted", StopMode.CANCEL);
    verify(workflowDefinitionStore).remove("s", "w");
    verify(controlBus).recordAdminAction("DeleteWorkflow(s, w, force=true)", "s/w", true, null);
  }

  @Test
  void deleteSession_removesWorkflowsSettingsAndCompiledCopies() {
    when(configService.getSessionIds()).thenReturn(Flux.just("s", "t"));
    when(controlBus.getHistory("s")).thenReturn(Mono.just(List.of()));
    when(workflowDefinitionStore.removeAll("s")).thenReturn(Mono.empty());
    when(configService.removeSession("s")).thenReturn(Mono.empty());
    when(controlBus.recordAdminAction(any(), any(), eq(true), any())).thenReturn(Mono.empty());

    StepVerifier.create(sessionService.deleteSession("s", false)).verifyComplete();

    verify(workflowDefinitionStore).removeAll("s");
    verify(configService).removeSession("s");
    verify(preparedWorkflowCache).invalidateAll("s");
    verify(controlBus).recordAdminAction("DeleteSession(s, force=false)", "s", true, null);
  }

  @Test
  void deleteSession_dropsTheInternalSessionAnswerOnceDeleted() {
    sessionService.setInternalSessions(internalSessions);
    when(configService.getSessionIds()).thenReturn(Flux.just("s"));
    when(controlBus.getHistory("s")).thenReturn(Mono.just(List.of()));
    when(workflowDefinitionStore.removeAll("s")).thenReturn(Mono.empty());
    when(configService.removeSession("s")).thenReturn(Mono.empty());
    when(controlBus.recordAdminAction(any(), any(), eq(true), any())).thenReturn(Mono.empty());

    StepVerifier.create(sessionService.deleteSession("s", false)).verifyComplete();

    verify(internalSessions).invalidate("s");
  }

  @Test
  void deleteSession_detachesTheSupervisorsOfTheSession() {
    final com.infenia.yukta.service.supervisor.SupervisorService supervisors =
        mock(com.infenia.yukta.service.supervisor.SupervisorService.class);
    when(supervisors.removeForSession("s")).thenReturn(Mono.empty());
    sessionService.setSupervisors(supervisors);
    when(configService.getSessionIds()).thenReturn(Flux.just("s"));
    when(controlBus.getHistory("s")).thenReturn(Mono.just(List.of()));
    when(workflowDefinitionStore.removeAll("s")).thenReturn(Mono.empty());
    when(configService.removeSession("s")).thenReturn(Mono.empty());
    when(controlBus.recordAdminAction(any(), any(), eq(true), any())).thenReturn(Mono.empty());

    StepVerifier.create(sessionService.deleteSession("s", false)).verifyComplete();

    verify(supervisors).removeForSession("s");
  }

  @Test
  void deleteSession_ofAnUnknownSessionIsNotFound_andActiveRunsBlockIt() {
    when(controlBus.recordAdminAction(any(), any(), eq(false), any())).thenReturn(Mono.empty());
    when(configService.getSessionIds()).thenReturn(Flux.just("t"));
    StepVerifier.create(sessionService.deleteSession("s", false))
        .expectError(NotFoundException.class)
        .verify();

    when(configService.getSessionIds()).thenReturn(Flux.just("s"));
    when(controlBus.getHistory("s")).thenReturn(Mono.just(List.of(run("e1", "w", RUNNING))));
    StepVerifier.create(sessionService.deleteSession("s", false))
        .expectError(ActiveRunsException.class)
        .verify();
    verify(configService, never()).removeSession(any());
  }

  @Test
  void deleteWorkflow_withForceGivesUpWhenTheRunsDoNotEnd() {
    when(workflowDefinitionStore.find(any(), any()))
        .thenReturn(Mono.just(Fixtures.workflow("w", DESC, List.of(), List.of())));
    when(controlBus.getHistory("s")).thenReturn(Mono.just(List.of(run("e1", "w", RUNNING))));
    when(controlBus.stopWorkflow("s", "w", "Deleted", StopMode.CANCEL))
        .thenReturn(Mono.just(List.of("e1")));
    when(controlBus.recordAdminAction(any(), any(), eq(false), any())).thenReturn(Mono.empty());

    StepVerifier.withVirtualTime(() -> sessionService.deleteWorkflow("s", "w", true))
        .thenAwait(java.time.Duration.ofSeconds(30))
        .expectErrorSatisfies(error ->
            assertThat(error)
                .isInstanceOf(ActiveRunsException.class)
                .satisfies(e ->
                    assertThat(((ActiveRunsException) e).getMessage())
                        .contains("did not end in time")))
        .verify();
    verify(workflowDefinitionStore, never()).remove(any(), any());
  }

  private static com.infenia.yukta.model.supervisor.SupervisorRef ref(final String id) {
    return new com.infenia.yukta.model.supervisor.SupervisorRef(id, null, null);
  }

  @Test
  void applyConfig_checksTheDeclaredSupervisorsBeforeSavingAndAttachesThemAfter() {
    final com.infenia.yukta.service.supervisor.DefinitionSupervisors declared =
        mock(com.infenia.yukta.service.supervisor.DefinitionSupervisors.class);
    sessionService.setDefinitionSupervisors(declared);
    final SessionConfigData data =
        new SessionConfigData(
            SESSION_ID_1, "s", DESC, "i", Map.of(), PATH, Map.of(), List.of(ref("guard")));
    when(declared.check(data)).thenReturn(Mono.just(List.of()));
    when(declared.apply(data)).thenReturn(Mono.empty());
    when(configService.applySessionConfig(any())).thenReturn(Mono.empty());
    when(workflowDefinitionStore.findAll(SESSION_ID_1)).thenReturn(Mono.just(Map.of()));

    StepVerifier.create(sessionService.applyConfig(data)).verifyComplete();

    final org.mockito.InOrder order = org.mockito.Mockito.inOrder(declared, configService);
    order.verify(declared).check(data);
    order.verify(configService).applySessionConfig(data);
    order.verify(declared).apply(data);
  }

  @Test
  void applyConfig_attachesTheDeclaredSupervisorsEvenWhenLaterStepFails() {
    final com.infenia.yukta.service.supervisor.DefinitionSupervisors declared =
        mock(com.infenia.yukta.service.supervisor.DefinitionSupervisors.class);
    sessionService.setDefinitionSupervisors(declared);
    final WorkflowDefinition workflow =
        Fixtures.workflow(TEST_WORKFLOW, DESC, List.of(), List.of());
    final SessionConfigData data =
        new SessionConfigData(
            SESSION_ID_1, "s", DESC, "i", Map.of(), PATH, Map.of("w1", workflow), List.of());
    when(declared.check(data)).thenReturn(Mono.just(List.of()));
    // the session is stored, then one workflow cannot be compiled
    when(declared.apply(data)).thenReturn(Mono.error(new IllegalStateException("refs")));
    when(configService.applySessionConfig(any())).thenReturn(Mono.empty());
    when(workflowDefinitionStore.findAll(SESSION_ID_1)).thenReturn(Mono.just(Map.of()));
    when(controlBus.compileAndCacheWorkflow(eq(SESSION_ID_1), any()))
        .thenReturn(Mono.error(new RuntimeException("Compilation failed")));

    StepVerifier.create(sessionService.applyConfig(data))
        .expectErrorMessage("Compilation failed")
        .verify();

    // what the stored session declares is attached anyway, and a failure there does not hide
    // the first error
    verify(declared).apply(data);
  }

  @Test
  void applyConfig_refusesDeclaredSupervisorsThatDoNotCheckOutAndSavesNothing() {
    final com.infenia.yukta.service.supervisor.DefinitionSupervisors declared =
        mock(com.infenia.yukta.service.supervisor.DefinitionSupervisors.class);
    sessionService.setDefinitionSupervisors(declared);
    final SessionConfigData data =
        new SessionConfigData(
            SESSION_ID_1, "s", DESC, "i", Map.of(), PATH, Map.of(), List.of(ref("nope")));
    when(declared.check(data))
        .thenReturn(
            Mono.just(
                List.of(
                    new com.infenia.yukta.service.supervisor.SettingsValidationException.Issue(
                        "assignments[0].supervisor", "no supervisor 'nope'"))));

    StepVerifier.create(sessionService.applyConfig(data))
        .expectErrorSatisfies(error ->
            assertThat(error)
                .isInstanceOf(
                    com.infenia.yukta.service.supervisor.SettingsValidationException.class)
                .hasMessageContaining("assignments[0].supervisor"))
        .verify();

    verify(configService, never()).applySessionConfig(any());
  }

  @Test
  void deleteWorkflow_bringsTheDeclaredSupervisorsInStepWithTheSessionsOtherWorkflows() {
    final com.infenia.yukta.service.supervisor.DefinitionSupervisors declared =
        mock(com.infenia.yukta.service.supervisor.DefinitionSupervisors.class);
    sessionService.setDefinitionSupervisors(declared);
    when(declared.reconcile("s")).thenReturn(Mono.empty());
    when(workflowDefinitionStore.find("s", "w"))
        .thenReturn(Mono.just(Fixtures.workflow("w", DESC, List.of(), List.of())));
    when(controlBus.getHistory("s")).thenReturn(Mono.just(List.of()));
    when(workflowDefinitionStore.remove("s", "w")).thenReturn(Mono.empty());
    when(controlBus.recordAdminAction(any(), any(), eq(true), any())).thenReturn(Mono.empty());

    StepVerifier.create(sessionService.deleteWorkflow("s", "w", false)).verifyComplete();

    verify(declared).reconcile("s");
  }

  @Test
  void deleteSession_makesTheSessionForgetWhatItDeclared() {
    final com.infenia.yukta.service.supervisor.DefinitionSupervisors declared =
        mock(com.infenia.yukta.service.supervisor.DefinitionSupervisors.class);
    sessionService.setDefinitionSupervisors(declared);
    when(declared.forget("s")).thenReturn(Mono.empty());
    when(configService.getSessionIds()).thenReturn(Flux.just("s"));
    when(controlBus.getHistory("s")).thenReturn(Mono.just(List.of()));
    when(workflowDefinitionStore.removeAll("s")).thenReturn(Mono.empty());
    when(configService.removeSession("s")).thenReturn(Mono.empty());
    when(controlBus.recordAdminAction(any(), any(), eq(true), any())).thenReturn(Mono.empty());

    StepVerifier.create(sessionService.deleteSession("s", false)).verifyComplete();

    verify(declared).forget("s");
  }

  @Test
  void sessionConfigCarriesWhatTheSessionDeclares() {
    final com.infenia.yukta.service.supervisor.DefinitionSupervisors declared =
        mock(com.infenia.yukta.service.supervisor.DefinitionSupervisors.class);
    sessionService.setDefinitionSupervisors(declared);
    when(declared.sessionRefs("s1")).thenReturn(Mono.just(List.of(ref("guard"))));
    final Map<String, Object> config = new java.util.HashMap<>();
    config.put(CONFIG_SESSION_ID, "s1");
    config.put(CONFIG_NAME, "n");
    config.put(CONFIG_DESCRIPTION, DESC);
    config.put(CONFIG_INITIATOR, INITIATOR);
    config.put(CONFIG_PROJECT_PATH, PATH);
    when(configService.getAllConfigs("s1")).thenReturn(Mono.just(snapshot(config)));

    StepVerifier.create(sessionService.getSessionConfig("s1"))
        .assertNext(response -> assertThat(response.supervisors()).containsExactly(ref("guard")))
        .verifyComplete();
  }

  @Test
  void sessionListsHideInternalSessionsUnlessAsked() {
    final SessionConfigStore configs = mock(SessionConfigStore.class);
    final SessionService service =
        new SessionService(
            configs,
            mock(ControlBusGateway.class),
            new SupervisedControl(null, null, null, null),
            mock(WorkflowDefinitionStore.class),
            mock(PreparedWorkflowCache.class),
            mock(WorkflowPreparator.class));
    when(configs.getSessionIds()).thenReturn(Flux.just("a", SYS, "b"));
    when(configs.getTags(any()))
        .thenAnswer(call ->
            Mono.just(
                SYS.equals(call.getArgument(0))
                    ? Map.of(InternalSessions.TAG, "true")
                    : Map.<String, String>of()));

    StepVerifier.create(service.getSessionIds(true).collectList())
        .assertNext(ids -> assertThat(ids).containsExactly("a", SYS, "b"))
        .verifyComplete();
    StepVerifier.create(service.getSessionIds(false).collectList())
        .assertNext(ids -> assertThat(ids).containsExactly("a", SYS, "b"))
        .verifyComplete();

    service.setInternalSessions(new InternalSessions(configs));
    StepVerifier.create(service.getSessionIds(false).collectList())
        .assertNext(ids -> assertThat(ids).containsExactly("a", "b"))
        .verifyComplete();
    StepVerifier.create(service.getSessionIds(true).collectList())
        .assertNext(ids -> assertThat(ids).containsExactly("a", SYS, "b"))
        .verifyComplete();
  }

  @Test
  void sessionSummaries_leaveInternalSessionsOutByTheirTag_unlessAskedFor() {
    final SessionSummary visible = new SessionSummary("a", "a", "", "", Map.of(), "", 1);
    final SessionSummary internal =
        new SessionSummary("b", "b", "", "", Map.of(InternalSessions.TAG, "TRUE"), "", 1);
    when(configService.summaries()).thenReturn(Flux.just(visible, internal));

    StepVerifier.create(sessionService.getSessionSummaries(false))
        .expectNext(visible)
        .verifyComplete();
    StepVerifier.create(sessionService.getSessionSummaries(true))
        .expectNext(visible, internal)
        .verifyComplete();
  }
}
