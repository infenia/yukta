// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.testing.Fixtures;
import jakarta.validation.Validator;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import tools.jackson.databind.json.JsonMapper;

/** Tests for {@link WorkflowDefinition}. */
@SuppressWarnings({
  "PMD.TooManyMethods",
  "PMD.AvoidDuplicateLiterals",
  "PMD.CommentDefaultAccessModifier",
  "PMD.TestClassWithoutTestCases",
  "PMD.FieldDeclarationsShouldBeAtStartOfClass"
})
@SpringJUnitConfig(WorkflowDefinitionTest.TestConfig.class)
@Tag("WorkflowDefinitionTest")
@NoArgsConstructor
class WorkflowDefinitionTest {

  /** Test configuration for validation. */
  @Configuration
  static class TestConfig {
    /**
     * Creates a validator bean.
     *
     * @return the validator
     */
    @Bean
    LocalValidatorFactoryBean validator() {
      return new LocalValidatorFactoryBean();
    }
  }

  /** The validator instance. */
  @Autowired private Validator validator;

  @Test
  void testWorkflowDefinition() {
    final Map<String, Object> config = Map.of("k", "v");
    final WorkflowDefinition.Node node = Fixtures.node("n", "t", config);
    assertThat(node.nodeId()).isEqualTo("n");
    assertThat(node.type()).isEqualTo("t");
    assertThat(node.config()).isEqualTo(config);

    final WorkflowDefinition.Edge edge = new WorkflowDefinition.Edge("s", "t", "p");
    assertThat(edge.source()).isEqualTo("s");
    assertThat(edge.target()).isEqualTo("t");
    assertThat(edge.sourcePort()).isEqualTo("p");

    final WorkflowDefinition def = Fixtures.workflow("wf-1", "d", List.of(node), null);
    assertThat(def.workflowId()).isEqualTo("wf-1");
    assertThat(def.description()).isEqualTo("d");
    assertThat(def.nodes()).hasSize(1);
    assertThat(def.edges()).isNotNull().isEmpty();

    final WorkflowDefinition defNullNodes = Fixtures.workflow("wf-2", "d", null, List.of(edge));
    assertThat(defNullNodes.nodes()).isNotNull().isEmpty();
    assertThat(defNullNodes.edges()).hasSize(1);
  }

  @Test
  void nodeGroupIsOptionalAndSurvivesJson() {
    final JsonMapper json = JsonMapper.builder().build();
    final WorkflowDefinition.Node grouped =
        json.readValue(
            "{\"nodeId\":\"lint.fail\",\"type\":\"BRANCH\",\"group\":\"lint\"}",
            WorkflowDefinition.Node.class);
    assertThat(grouped.group()).isEqualTo("lint");
    assertThat(grouped.config()).isEmpty();
    assertThat(json.readValue(json.writeValueAsString(grouped), WorkflowDefinition.Node.class))
        .isEqualTo(grouped);
    assertThat(
            json.readValue("{\"nodeId\":\"a\",\"type\":\"B\"}", WorkflowDefinition.Node.class)
                .group())
        .isNull();
    assertThat(Fixtures.node("a", "B", Map.of()).group()).isNull();
  }

  @Test
  void testWorkflowDefinitionImmutability() {
    final WorkflowDefinition.Node node = Fixtures.node("n1", "t1", null);
    final WorkflowDefinition.Edge edge = new WorkflowDefinition.Edge("n1", "n2", "default");
    final WorkflowDefinition def = Fixtures.workflow("wf-3", "desc", List.of(node), List.of(edge));

    assertThat(def.nodes()).isNotNull().hasSize(1);
    assertThat(def.edges()).isNotNull().hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"wf-1", "workflow-123", "my-workflow-id"})
  void validationShouldNotFailWithValidWorkflowId(final String workflowId) {
    final WorkflowDefinition.Node node = Fixtures.node("n1", "t1", null);
    final var def = Fixtures.workflow(workflowId, "desc", List.of(node), null);
    final var result = validator.validateProperty(def, "workflowId");
    assertThat(result).isEmpty();
  }

  @ParameterizedTest
  @NullSource
  @EmptySource
  @ValueSource(strings = {" ", "\t", "\n"})
  void validationShouldFailWithInvalidWorkflowId(final String workflowId) {
    final WorkflowDefinition.Node node = Fixtures.node("n1", "t1", null);
    final var def = Fixtures.workflow(workflowId, "desc", List.of(node), null);
    final var result = validator.validateProperty(def, "workflowId");
    assertThat(result).isNotEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"d", "description", "This is a workflow description"})
  void validationShouldNotFailWithValidDescription(final String description) {
    final WorkflowDefinition.Node node = Fixtures.node("n1", "t1", null);
    final var def = Fixtures.workflow("wf-1", description, List.of(node), null);
    final var result = validator.validateProperty(def, "description");
    assertThat(result).isEmpty();
  }

  @ParameterizedTest
  @NullSource
  @EmptySource
  @ValueSource(strings = {" ", "\t", "\n"})
  void validationShouldFailWithInvalidDescription(final String description) {
    final WorkflowDefinition.Node node = Fixtures.node("n1", "t1", null);
    final var def = Fixtures.workflow("wf-1", description, List.of(node), null);
    final var result = validator.validateProperty(def, "description");
    assertThat(result).isNotEmpty();
  }

  @Test
  void validationShouldFailWhenDescriptionExceedsMaxLength() {
    final WorkflowDefinition.Node node = Fixtures.node("n1", "t1", null);
    final var tooLongDescription = "a".repeat(257);
    final var def = Fixtures.workflow("wf-1", tooLongDescription, List.of(node), null);
    final var result = validator.validateProperty(def, "description");
    assertThat(result).isNotEmpty();
  }

  @Test
  void validationShouldNotFailWithValidNodes() {
    final WorkflowDefinition.Node node = Fixtures.node("n1", "t1", null);
    final var def = Fixtures.workflow("wf-1", "desc", List.of(node), null);
    final var result = validator.validateProperty(def, "nodes");
    assertThat(result).isEmpty();
  }

  @ParameterizedTest
  @NullSource
  void validationShouldFailWithNullOrEmptyNodes(final List<WorkflowDefinition.Node> nodes) {
    final var def = Fixtures.workflow("wf-1", "desc", nodes, null);
    final var result = validator.validateProperty(def, "nodes");
    assertThat(result).isNotEmpty();
  }

  @Test
  void validationShouldFailWithEmptyNodesList() {
    final var def = Fixtures.workflow("wf-1", "desc", List.of(), null);
    final var result = validator.validateProperty(def, "nodes");
    assertThat(result).isNotEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"n1", "node-1", "my-node-id"})
  void nodeShouldNotFailValidationWithValidNodeId(final String nodeId) {
    final var node = Fixtures.node(nodeId, "type", null);
    final var result = validator.validateProperty(node, "nodeId");
    assertThat(result).isEmpty();
  }

  @ParameterizedTest
  @NullSource
  @EmptySource
  @ValueSource(strings = {" ", "\t", "\n"})
  void nodeShouldFailValidationWithInvalidNodeId(final String nodeId) {
    final var node = Fixtures.node(nodeId, "type", null);
    final var result = validator.validateProperty(node, "nodeId");
    assertThat(result).isNotEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"t", "plugin-type", "TriggerPlugin"})
  void nodeShouldNotFailValidationWithValidType(final String type) {
    final var node = Fixtures.node("n1", type, null);
    final var result = validator.validateProperty(node, "type");
    assertThat(result).isEmpty();
  }

  @ParameterizedTest
  @NullSource
  @EmptySource
  @ValueSource(strings = {" ", "\t", "\n"})
  void nodeShouldFailValidationWithInvalidType(final String type) {
    final var node = Fixtures.node("n1", type, null);
    final var result = validator.validateProperty(node, "type");
    assertThat(result).isNotEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"s1", "source-node", "start"})
  void edgeShouldNotFailValidationWithValidSource(final String source) {
    final var edge = new WorkflowDefinition.Edge(source, "t1", "default");
    final var result = validator.validateProperty(edge, "source");
    assertThat(result).isEmpty();
  }

  @ParameterizedTest
  @NullSource
  @EmptySource
  @ValueSource(strings = {" ", "\t", "\n"})
  void edgeShouldFailValidationWithInvalidSource(final String source) {
    final var edge = new WorkflowDefinition.Edge(source, "t1", "default");
    final var result = validator.validateProperty(edge, "source");
    assertThat(result).isNotEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"t1", "target-node", "end"})
  void edgeShouldNotFailValidationWithValidTarget(final String target) {
    final var edge = new WorkflowDefinition.Edge("s1", target, "default");
    final var result = validator.validateProperty(edge, "target");
    assertThat(result).isEmpty();
  }

  @ParameterizedTest
  @NullSource
  @EmptySource
  @ValueSource(strings = {" ", "\t", "\n"})
  void edgeShouldFailValidationWithInvalidTarget(final String target) {
    final var edge = new WorkflowDefinition.Edge("s1", target, "default");
    final var result = validator.validateProperty(edge, "target");
    assertThat(result).isNotEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"teal", "sky", "violet", "magenta", "stone"})
  void paletteColorsAreAccepted(final String color) {
    final var node = new WorkflowDefinition.Node("n", "t", Map.of(), "g", color);
    final var definition =
        new WorkflowDefinition("w", "d", List.of(node), List.of(), List.of(), Map.of("g", color));
    assertThat(validator.validate(definition)).isEmpty();
  }

  @Test
  void blankNodeDescriptionBecomesNull() {
    assertThat(new WorkflowDefinition.Node("n", "t", null, null, null, "  ").description())
        .isNull();
    assertThat(new WorkflowDefinition.Node("n", "t", null, null, null, "hi").description())
        .isEqualTo("hi");
  }

  @Test
  void tooLongNodeDescriptionIsRejected() {
    final var node = new WorkflowDefinition.Node("n", "t", null, null, null, "x".repeat(1001));
    assertThat(validator.validateProperty(node, "description")).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"red", "#ff0000", "Teal", ""})
  void colorsOutsideThePaletteAreRejected(final String color) {
    assertThat(validator.validateProperty(new WorkflowDefinition.NodeUi(color), "color"))
        .hasSize(1);
    final var definition =
        new WorkflowDefinition("w", "d", List.of(), List.of(), List.of(), Map.of("g", color));
    assertThat(validator.validateProperty(definition.ui(), "groupColors")).hasSize(1);
  }

  @Test
  void aWorkflowWithoutColorsHasNoUi() {
    final var definition = new WorkflowDefinition("w", "d", List.of(), List.of(), List.of(), null);
    assertThat(definition.ui()).isNull();
    assertThat(WorkflowDefinition.WorkflowUi.of(Map.of())).isNull();
    assertThat(new WorkflowDefinition.WorkflowUi(null).groupColors()).isEmpty();
  }

  @Test
  void colorIsOptional() {
    final var node = Fixtures.node("n", "t", Map.of());
    assertThat(node.ui()).isNull();
  }

  /** A definition saved before schemaVersion existed (no field) still loads, as version 1. */
  private static final String PRE_VERSION_JSON =
      "{\"workflowId\":\"w\",\"description\":\"d\","
          + "\"nodes\":[{\"nodeId\":\"a\",\"type\":\"B\"}],\"edges\":[]}";

  @Test
  void schemaVersion_absentReadsAsCurrent_andIsWrittenFirst() {
    final JsonMapper json = JsonMapper.builder().build();
    final WorkflowDefinition read = json.readValue(PRE_VERSION_JSON, WorkflowDefinition.class);

    assertThat(read.schemaVersion()).isEqualTo(WorkflowDefinition.SCHEMA_VERSION);
    assertThat(json.writeValueAsString(read)).startsWith("{\"schemaVersion\":1,");
  }

  @Test
  void colorsOfARowSavedBeforeUi_areReadAndWrittenUnderUi() {
    final JsonMapper json = JsonMapper.builder().build();
    final String old =
        "{\"workflowId\":\"w\",\"nodes\":[{\"nodeId\":\"a\",\"type\":\"B\",\"color\":\"teal\"}],"
            + "\"groupColors\":{\"g\":\"sky\"},\"supervisors\":[]}";
    final WorkflowDefinition read = json.readValue(old, WorkflowDefinition.class);
    final String written = json.writeValueAsString(read);

    assertThat(written)
        .contains("\"ui\":{\"color\":\"teal\"}", "\"ui\":{\"groupColors\":{\"g\":\"sky\"}}")
        .doesNotContain("supervisors");
    assertThat(json.readValue(written, WorkflowDefinition.class)).isEqualTo(read);
  }

  @Test
  void schemaVersion_laterThanTheServerReads_isRefusedWithCode() {
    final JsonMapper json = JsonMapper.builder().build();
    final String future =
        PRE_VERSION_JSON.replace("{\"workflowId\"", "{\"schemaVersion\":2,\"workflowId\"");

    assertThatThrownBy(() -> json.readValue(future, WorkflowDefinition.class))
        .rootCause()
        .isInstanceOf(UnsupportedSchemaVersionException.class)
        .hasMessageContaining("schemaVersion 2")
        .hasMessageContaining("reads 1");
    assertThat(UnsupportedSchemaVersionException.CODE).isEqualTo("UNSUPPORTED_SCHEMA_VERSION");
  }
}
