// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.control.SupervisedControl;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.orchestrator.preparator.WorkflowPreparator;
import com.infenia.yukta.service.session.SessionService;
import com.infenia.yukta.service.sessionstore.SessionConfigStore;
import com.infenia.yukta.service.supervisor.DefinitionSupervisors;
import com.infenia.yukta.service.workflow.store.DefinitionRevision;
import com.infenia.yukta.service.workflow.store.PreparedWorkflowCache;
import com.infenia.yukta.service.workflow.store.WorkflowDefinitionStore;
import com.infenia.yukta.testing.Fixtures;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@NoArgsConstructor
@SuppressWarnings("PMD.CommentRequired")
class WorkflowVersionProviderTest {

  private final WorkflowDefinitionStore definitions = mock(WorkflowDefinitionStore.class);
  private final ControlBusGateway controlBus = mock(ControlBusGateway.class);
  private final DefinitionSupervisors declared = mock(DefinitionSupervisors.class);
  private final SessionConfigStore stored = mock(SessionConfigStore.class);
  private final WorkflowPreparator preparator = mock(WorkflowPreparator.class);
  private final SessionService sessions =
      new SessionService(
          stored,
          controlBus,
          mock(SupervisedControl.class),
          definitions,
          mock(PreparedWorkflowCache.class),
          preparator);
  private final WorkflowVersionProvider provider =
      new WorkflowVersionProvider(definitions, sessions);

  {
    when(declared.reconcile(any())).thenReturn(Mono.empty());
    when(stored.getSessionIds()).thenReturn(Flux.just("s"));
    when(preparator.prepareWorkflow(any())).thenReturn(Mono.empty());
    sessions.setDefinitionSupervisors(declared);
    when(declared.require(any(), any())).thenReturn(Mono.empty());
  }

  private static WorkflowDefinition definition(final String... nodeIds) {
    return Fixtures.workflow(
        "w1",
        "d",
        java.util.Arrays.stream(nodeIds).map(id -> Fixtures.node(id, "T", Map.of())).toList(),
        List.of());
  }

  @Test
  void versions_listsTheRevisions() {
    final DefinitionRevision revision = new DefinitionRevision("0001-a", Instant.EPOCH);
    when(definitions.revisions("s", "w1")).thenReturn(Flux.just(revision));

    StepVerifier.create(provider.versions("s", "w1"))
        .assertNext(result -> assertThat(result.versions()).containsExactly(revision))
        .verifyComplete();
  }

  @Test
  void diff_comparesWithTheCurrentDefinitionWhenToIsOmitted() {
    when(definitions.findRevision("s", "w1", "0001-a")).thenReturn(Mono.just(definition("a")));
    when(definitions.find("s", "w1")).thenReturn(Mono.just(definition("a", "b")));
    when(definitions.findRevision("s", "w1", "0002-b")).thenReturn(Mono.just(definition("a", "c")));

    StepVerifier.create(provider.diff("s", "w1", "0001-a", null))
        .assertNext(diff -> assertThat(diff.addedNodes()).containsExactly("b"))
        .verifyComplete();
    StepVerifier.create(provider.diff("s", "w1", "0001-a", " "))
        .assertNext(diff -> assertThat(diff.addedNodes()).containsExactly("b"))
        .verifyComplete();
    StepVerifier.create(provider.diff("s", "w1", "0001-a", "0002-b"))
        .assertNext(diff -> assertThat(diff.addedNodes()).containsExactly("c"))
        .verifyComplete();
  }

  @Test
  void diff_needsFrom_andAnUnknownVersionIsNotFound() {
    StepVerifier.create(provider.diff("s", "w1", " ", null))
        .verifyError(IllegalArgumentException.class);
    StepVerifier.create(provider.diff("s", "w1", null, null))
        .verifyError(IllegalArgumentException.class);
    when(definitions.findRevision("s", "w1", "nope")).thenReturn(Mono.empty());
    when(definitions.find("s", "w1")).thenReturn(Mono.just(definition("a")));

    StepVerifier.create(provider.diff("s", "w1", "nope", null))
        .verifyError(NotFoundException.class);
  }

  @Test
  void rollback_savesTheOldVersionAndPreparesIt() {
    final WorkflowDefinition old = definition("a");
    when(definitions.findRevision("s", "w1", "0001-a")).thenReturn(Mono.just(old));
    when(definitions.find("s", "w1")).thenReturn(Mono.just(definition("current")));
    when(definitions.save("s", old)).thenReturn(Mono.empty());
    when(controlBus.compileAndCacheWorkflow("s", old)).thenReturn(Mono.empty());

    StepVerifier.create(provider.rollback("s", "w1", "0001-a"))
        .assertNext(result -> assertThat(result.version()).isEqualTo("0001-a"))
        .verifyComplete();
    verify(definitions).save("s", old);
  }

  @Test
  void rollback_refusesVersionWhoseSupervisorIsGone_andSavesNothing() {
    final WorkflowDefinition old = definition("a");
    when(definitions.findRevision("s", "w1", "0001-a")).thenReturn(Mono.just(old));
    when(definitions.find("s", "w1")).thenReturn(Mono.empty());
    when(declared.require(any(), eq(old)))
        .thenReturn(Mono.error(new IllegalStateException("no supervisor 'audit'")));

    StepVerifier.create(provider.rollback("s", "w1", "0001-a"))
        .expectErrorMessage("no supervisor 'audit'")
        .verify();
    verify(definitions, org.mockito.Mockito.never())
        .save(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void rollback_putsTheCurrentDefinitionBackWhenTheOldOneDoesNotCompile() {
    final WorkflowDefinition old = definition("a");
    final WorkflowDefinition current = definition("current");
    when(definitions.findRevision("s", "w1", "0001-a")).thenReturn(Mono.just(old));
    when(definitions.find("s", "w1")).thenReturn(Mono.just(current));
    when(definitions.save("s", old)).thenReturn(Mono.empty());
    when(definitions.replaceIfCurrent("s", old, Optional.of(current))).thenReturn(Mono.just(true));
    when(controlBus.compileAndCacheWorkflow("s", old))
        .thenReturn(Mono.error(new IllegalStateException("plugin type removed")));

    StepVerifier.create(provider.rollback("s", "w1", "0001-a"))
        .verifyErrorMessage("plugin type removed");
    verify(definitions).replaceIfCurrent("s", old, Optional.of(current));
  }

  @Test
  void rollback_needsKnownVersion() {
    when(definitions.findRevision("s", "w1", "nope")).thenReturn(Mono.empty());

    StepVerifier.create(provider.rollback("s", "w1", " "))
        .verifyError(IllegalArgumentException.class);
    StepVerifier.create(provider.rollback("s", "w1", null))
        .verifyError(IllegalArgumentException.class);
    StepVerifier.create(provider.rollback("s", "w1", "nope")).verifyError(NotFoundException.class);
  }

  @Test
  void note_storesTheStrippedNote() {
    when(definitions.saveNote("s", "w1", "0001-a", "why")).thenReturn(Mono.empty());

    StepVerifier.create(provider.note("s", "w1", "0001-a", "  why "))
        .assertNext(result -> assertThat(result.note()).isEqualTo("why"))
        .verifyComplete();
  }

  @Test
  void note_requiresVersion() {
    StepVerifier.create(provider.note("s", "w1", " ", "x"))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void note_withoutText_clearsTheNote() {
    when(definitions.saveNote("s", "w1", "0001-a", "")).thenReturn(Mono.empty());

    StepVerifier.create(provider.note("s", "w1", "0001-a", null))
        .assertNext(result -> assertThat(result.note()).isEmpty())
        .verifyComplete();
    StepVerifier.create(provider.note("s", "w1", null, "x"))
        .expectError(IllegalArgumentException.class)
        .verify();
  }
}
