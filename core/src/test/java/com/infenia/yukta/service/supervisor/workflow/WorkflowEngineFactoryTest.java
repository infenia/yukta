// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.infenia.yukta.plugin.control.SupervisorCategory;
import com.infenia.yukta.plugin.control.engine.EngineDescriptor;
import com.infenia.yukta.plugin.core.ConfigField;
import com.infenia.yukta.service.redact.InputRedactor;
import com.infenia.yukta.service.sessionstore.InternalSessions;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** Tests for the catalog entry and the settings declared by {@link WorkflowEngineFactory}. */
@NoArgsConstructor
class WorkflowEngineFactoryTest {

  private final WorkflowEngineFactory factory =
      new WorkflowEngineFactory(
          mock(SupervisorWorkflowRunner.class),
          mock(InternalSessions.class),
          mock(InputRedactor.class));

  @Test
  void describesItselfAndDeclaresItsSettings() {
    final EngineDescriptor described = factory.describe();

    assertThat(factory.type()).isEqualTo("workflow");
    assertThat(described.name()).isEqualTo("Workflow");
    assertThat(described.category()).isEqualTo(SupervisorCategory.ON_THIS_SERVER);
    assertThat(described.canInitiate()).isFalse();
    assertThat(described.drivers())
        .containsExactly(com.infenia.yukta.plugin.control.engine.Signal.Kind.EVENT);
    assertThat(described.uiDesign()).isPresent();
    assertThat(described.exampleSettings())
        .containsEntry("sessionId", "supervisors")
        .containsEntry("workflowId", "triage");
    assertThat(factory.getConfigSchema())
        .extracting(ConfigField::name)
        .containsExactly("sessionId", "workflowId", "events", "when", "maxConcurrent", "timeout");
    assertThat(factory.getConfigSchema())
        .filteredOn(ConfigField::required)
        .extracting(ConfigField::name)
        .containsExactly("sessionId", "workflowId", "events");
  }
}
