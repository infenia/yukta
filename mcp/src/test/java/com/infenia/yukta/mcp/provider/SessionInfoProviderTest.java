// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.mcp.dto.PluginReference;
import com.infenia.yukta.mcp.dto.SessionCreationGuide;
import com.infenia.yukta.model.session.SessionConfigData;
import com.infenia.yukta.plugin.core.Plugin;
import com.infenia.yukta.plugin.core.PluginCategory;
import com.infenia.yukta.plugin.core.PluginDescriptor;
import com.infenia.yukta.service.plugin.PluginRegistry;
import com.infenia.yukta.service.session.SessionService;
import com.infenia.yukta.testing.Fixtures;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

class SessionInfoProviderTest {

  private SessionInfoProvider provider;
  private SessionService sessionService;
  private PluginRegistry registry;

  @BeforeEach
  void setUp() {
    sessionService = mock(SessionService.class);
    registry = mock(PluginRegistry.class);
    provider = new SessionInfoProvider(sessionService, registry);
  }

  @Test
  void testGetSessionDetails() {
    final var wf = Fixtures.workflow("wf-1", "d", List.of(), List.of());
    final var config =
        new com.infenia.yukta.model.session.SessionConfigResponse(
            "session-1",
            "Test Session",
            "desc",
            "initiator",
            Map.of(),
            "/path",
            Map.of("wf-1", wf));
    when(sessionService.getSessionConfig("session-1")).thenReturn(Mono.just(config));

    StepVerifier.create(provider.getSessionDetails("session-1"))
        .expectNextMatches(details ->
            details.sessionId().equals("session-1") && details.workflowIds().contains("wf-1"))
        .verifyComplete();
  }

  @Test
  void testGetSessionDetailsNotFound() {
    when(sessionService.getSessionConfig("nope")).thenReturn(Mono.empty());

    StepVerifier.create(provider.getSessionDetails("nope"))
        .expectErrorMatches(error ->
            error instanceof IllegalArgumentException
                && error.getMessage().contains("Session not found: nope"))
        .verify();
  }

  @Test
  void testListSessionsSkipsFailingSession() {
    when(sessionService.getSessionIds(false)).thenReturn(Flux.just("s1", "s2"));
    final var wf = Fixtures.workflow("wf-1", "d", List.of(), List.of());
    final var config =
        new com.infenia.yukta.model.session.SessionConfigResponse(
            "s1", "Test Session", "desc", "initiator", Map.of(), "/path", Map.of("wf-1", wf));
    when(sessionService.getSessionConfig("s1")).thenReturn(Mono.just(config));
    when(sessionService.getSessionConfig("s2"))
        .thenReturn(Mono.error(new RuntimeException("fail")));

    StepVerifier.create(provider.listSessions(false))
        .expectNextMatches(sessions ->
            sessions.size() == 1
                && sessions.get(0).sessionId().equals("s1")
                && sessions.get(0).workflowCount() == 1)
        .verifyComplete();
  }

  @Test
  void testListSessionsMultiple() {
    when(sessionService.getSessionIds(false)).thenReturn(Flux.just("s1", "s2", "s3"));
    final var wf = Fixtures.workflow("wf", "d", List.of(), List.of());
    final var config1 =
        new com.infenia.yukta.model.session.SessionConfigResponse(
            "s1", "Test Session 1", "desc", "initiator", Map.of(), "/path", Map.of("wf", wf));
    final var config2 =
        new com.infenia.yukta.model.session.SessionConfigResponse(
            "s2", "Test Session 2", "desc", "initiator", Map.of(), "/path", Map.of());
    final var config3 =
        new com.infenia.yukta.model.session.SessionConfigResponse(
            "s3", "Test Session 3", "desc", "initiator", Map.of(), "/path", Map.of());
    when(sessionService.getSessionConfig("s1")).thenReturn(Mono.just(config1));
    when(sessionService.getSessionConfig("s2")).thenReturn(Mono.just(config2));
    when(sessionService.getSessionConfig("s3")).thenReturn(Mono.just(config3));

    StepVerifier.create(provider.listSessions(false))
        .expectNextMatches(sessions -> sessions.size() == 3)
        .verifyComplete();
  }

  @Test
  void testGetSessionCreationInstructions() {
    SessionCreationGuide guide = provider.getSessionCreationInstructions();

    assertNotNull(guide);
    assertNotNull(guide.namingConventions());
    assertFalse(guide.namingConventions().isEmpty());
    assertNotNull(guide.configurationStructure());
    assertFalse(guide.configurationStructure().isEmpty());
    assertNotNull(guide.exampleSessionConfig());
    assertFalse(guide.exampleSessionConfig().isEmpty());
    assertTrue(guide.exampleSessionConfig().contains("workflows"));
  }

  @Test
  void testGetSessionCreationInstructionsWithPlugins() {
    Plugin plugin1 = mock(Plugin.class);
    when(plugin1.getType()).thenReturn("test-plugin");
    when(plugin1.getCategory()).thenReturn(PluginCategory.PROCESSOR);
    when(plugin1.describe())
        .thenReturn(new PluginDescriptor("Test plugin description", "", Optional.empty()));

    Plugin plugin2 = mock(Plugin.class);
    when(plugin2.getType()).thenReturn("another-plugin");
    when(plugin2.getCategory()).thenReturn(PluginCategory.TRIGGER);
    when(plugin2.describe())
        .thenReturn(new PluginDescriptor("Another plugin", "", Optional.empty()));

    when(registry.listPlugins()).thenReturn(List.of(plugin1, plugin2));

    SessionCreationGuide guide = provider.getSessionCreationInstructions();

    assertNotNull(guide);
    assertNotNull(guide.availablePlugins());
    assertFalse(guide.availablePlugins().isEmpty());

    List<PluginReference> plugins = guide.availablePlugins();
    assertTrue(
        plugins.stream()
            .anyMatch(p ->
                p.type().equals("test-plugin")
                    && p.category().equals("PROCESSOR")
                    && p.description().equals("Test plugin description")));
    assertTrue(
        plugins.stream()
            .anyMatch(p ->
                p.type().equals("another-plugin")
                    && p.category().equals("TRIGGER")
                    && p.description().equals("Another plugin")));
  }

  private static SessionConfigData config() {
    return new SessionConfigData("s1", "n", "d", "i", Map.of(), null, Map.of());
  }

  @Test
  void testCreateSession() {
    when(sessionService.getSessionIds()).thenReturn(reactor.core.publisher.Flux.just("other"));
    when(sessionService.applyConfig(org.mockito.ArgumentMatchers.any())).thenReturn(Mono.empty());

    StepVerifier.create(provider.createSession(config(), false))
        .expectNextMatches(res ->
            res.success() && res.sessionId().equals("s1") && res.createdWorkflows().isEmpty())
        .verifyComplete();
  }

  @Test
  void testCreateSessionRefusesAnExistingSessionWithoutOverwrite() {
    when(sessionService.getSessionIds()).thenReturn(reactor.core.publisher.Flux.just("s1"));

    StepVerifier.create(provider.createSession(config(), false))
        .expectErrorSatisfies(e ->
            org.assertj.core.api.Assertions.assertThat(e)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Session s1 already exists")
                .hasMessageContaining("overwrite=true"))
        .verify();
    org.mockito.Mockito.verify(sessionService, org.mockito.Mockito.never())
        .applyConfig(org.mockito.ArgumentMatchers.any());
  }

  @Test
  void testCreateSessionOverwriteNamesTheRemovedWorkflows() {
    when(sessionService.getSessionIds()).thenReturn(reactor.core.publisher.Flux.just("s1"));
    final var old = com.infenia.yukta.testing.Fixtures.workflow("old", "d", List.of(), List.of());
    when(sessionService.getSessionConfig("s1"))
        .thenReturn(
            Mono.just(
                new com.infenia.yukta.model.session.SessionConfigResponse(
                    "s1", "n", "d", "i", Map.of(), null, Map.of("old", old))));
    when(sessionService.applyConfig(org.mockito.ArgumentMatchers.any())).thenReturn(Mono.empty());

    StepVerifier.create(provider.createSession(config(), true))
        .assertNext(res ->
            org.assertj.core.api.Assertions.assertThat(res.warnings())
                .containsExactly("Removed workflow old: the new config does not list it."))
        .verifyComplete();
  }

  @Test
  void testCreateSessionOverwriteKeepsWorkflowsTheNewConfigListsWithoutWarning() {
    when(sessionService.getSessionIds()).thenReturn(reactor.core.publisher.Flux.just("s1"));
    final var kept = com.infenia.yukta.testing.Fixtures.workflow("keep", "d", List.of(), List.of());
    when(sessionService.getSessionConfig("s1"))
        .thenReturn(
            Mono.just(
                new com.infenia.yukta.model.session.SessionConfigResponse(
                    "s1", "n", "d", "i", Map.of(), null, Map.of("keep", kept))));
    when(sessionService.applyConfig(org.mockito.ArgumentMatchers.any())).thenReturn(Mono.empty());
    final var config =
        new SessionConfigData("s1", "n", "d", "i", Map.of(), null, Map.of("keep", kept));

    StepVerifier.create(provider.createSession(config, true))
        .assertNext(res -> org.assertj.core.api.Assertions.assertThat(res.warnings()).isEmpty())
        .verifyComplete();
  }

  @Test
  void testCreateSessionErrorPassesThroughUnchanged() {
    when(sessionService.getSessionIds()).thenReturn(reactor.core.publisher.Flux.empty());
    final var failure = new IllegalStateException("Config error");
    when(sessionService.applyConfig(org.mockito.ArgumentMatchers.any()))
        .thenReturn(Mono.error(failure));

    StepVerifier.create(provider.createSession(config(), false))
        .expectErrorMatches(failure::equals)
        .verify();
  }

  @Test
  void testGuideExampleParsesIntoTheRealModel() {
    when(registry.listPlugins()).thenReturn(List.of());
    final String example = provider.getSessionCreationInstructions().exampleSessionConfig();

    // fails on unknown properties, as the server does
    final SessionConfigData config =
        JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build()
            .readValue(example, com.infenia.yukta.mcp.dto.SessionDefinition.class)
            .toData();

    assertEquals("demo", config.sessionId());
    final var workflow = config.workflows().get("greet");
    assertEquals(3, workflow.nodes().size());
    assertEquals("trigger", workflow.edges().get(0).source());
    assertEquals("map", workflow.edges().get(0).target());
  }

  @Test
  void deleteSessionAndWorkflow_delegateToTheServiceAndDescribeTheResult() {
    when(sessionService.deleteSession("s", true)).thenReturn(Mono.empty());
    when(sessionService.deleteWorkflow("s", "w", false)).thenReturn(Mono.empty());

    StepVerifier.create(provider.deleteSession("s", true))
        .assertNext(r -> {
          org.assertj.core.api.Assertions.assertThat(r.action()).isEqualTo("DELETE_SESSION");
          org.assertj.core.api.Assertions.assertThat(r.message()).contains("s");
        })
        .verifyComplete();
    StepVerifier.create(provider.deleteWorkflow("s", "w", false))
        .assertNext(r ->
            org.assertj.core.api.Assertions.assertThat(r.action()).isEqualTo("DELETE_WORKFLOW"))
        .verifyComplete();
  }
}
