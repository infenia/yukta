// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.request;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.infenia.yukta.model.supervisor.SupervisorRef;
import com.infenia.yukta.model.workflow.WorkflowAdmission;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * API request DTO for workflow definitions.
 *
 * <p>Represents a Directed Acyclic Graph (DAG) of plugins for execution. This DTO is used for API
 * input and is independent of the internal {@link
 * com.infenia.yukta.model.workflow.WorkflowDefinition} domain model.
 *
 * @param workflowId unique identifier for the workflow
 * @param description a human-readable description of the workflow
 * @param nodes the list of nodes in the DAG
 * @param edges the list of edges connecting the nodes
 * @param supervisors the supervisors declared for this workflow, attached when it is saved
 * @param ui how the workflow is drawn, or null
 * @param admission how runs are admitted on top of the server's limits, or null for nothing more
 * @param durable whether an interrupted run may be resumed; null means yes
 * @param schemaVersion the version of the definition format, null for the current one
 */
@Schema(description = "Definition of a reactive workflow DAG")
public record WorkflowDefinitionRequest(
    @Schema(description = "Unique workflow identifier")
        @NotBlank(message = "Workflow ID is mandatory")
        String workflowId,
    @Schema(
            description =
                "A human-readable description of the workflow (optional; defaults to the workflow"
                    + " ID)",
            example = "Quality check")
        @Size(max = 256, message = "Workflow description must be at most 256 characters")
        String description,
    @Schema(description = "Nodes in the workflow")
        @NotEmpty(message = "Workflow must contain at least one node")
        List<@Valid @NotNull(message = "Node cannot be null") NodeRequest> nodes,
    @Schema(description = "Edges connecting the nodes")
        @NotNull(message = "Edges list cannot be null")
        List<@Valid @NotNull(message = "Edge cannot be null") EdgeRequest> edges,
    @Schema(description = "What supervisors own in this workflow; assigned when it is saved")
        @JsonProperty("assignments")
        @JsonAlias("supervisors")
        @Size(max = 20, message = "A workflow declares at most 20 assignments")
        List<@Valid @NotNull(message = "Assignment cannot be null") SupervisorRef> supervisors,
    @Schema(description = "How the workflow is drawn; runs do not use it", nullable = true) @Valid
        WorkflowDefinition.@Nullable WorkflowUi ui,
    @Schema(description = "How runs are admitted on top of the server's limits", nullable = true)
        @Valid
        @Nullable WorkflowAdmission admission,
    @Schema(
            description =
                "Whether an interrupted run of this workflow may be resumed after a restart"
                    + " (default true); false for a workflow that must not run twice",
            nullable = true)
        @Nullable Boolean durable,
    @Schema(
            description =
                "Version of the definition format; absent counts as 1, a later one is refused",
            example = "1",
            nullable = true)
        @Nullable Integer schemaVersion) {

  /**
   * A workflow whose runs are durable as the server is.
   *
   * @param workflowId unique identifier for the workflow
   * @param description a human-readable description of the workflow
   * @param nodes the list of nodes in the DAG
   * @param edges the list of edges connecting the nodes
   * @param supervisors the supervisors declared for this workflow
   * @param groupColors the palette color of a group (by group name), for display only
   * @param admission how runs are admitted on top of the server's limits, or null for nothing more
   */
  public WorkflowDefinitionRequest(
      final String workflowId,
      final String description,
      final List<NodeRequest> nodes,
      final List<EdgeRequest> edges,
      final List<SupervisorRef> supervisors,
      final Map<String, String> groupColors,
      @Nullable final WorkflowAdmission admission) {
    this(
        workflowId,
        description,
        nodes,
        edges,
        supervisors,
        WorkflowDefinition.WorkflowUi.of(groupColors),
        admission,
        null,
        null);
  }

  /**
   * A workflow without admission settings.
   *
   * @param workflowId unique identifier for the workflow
   * @param description a human-readable description of the workflow
   * @param nodes the list of nodes in the DAG
   * @param edges the list of edges connecting the nodes
   * @param supervisors the supervisors declared for this workflow
   * @param groupColors the palette color of a group (by group name), for display only
   */
  public WorkflowDefinitionRequest(
      final String workflowId,
      final String description,
      final List<NodeRequest> nodes,
      final List<EdgeRequest> edges,
      final List<SupervisorRef> supervisors,
      final Map<String, String> groupColors) {
    this(workflowId, description, nodes, edges, supervisors, groupColors, null);
  }

  /**
   * A workflow without group colors.
   *
   * @param workflowId unique identifier for the workflow
   * @param description a human-readable description of the workflow
   * @param nodes the list of nodes in the DAG
   * @param edges the list of edges connecting the nodes
   * @param supervisors the supervisors declared for this workflow
   */
  public WorkflowDefinitionRequest(
      final String workflowId,
      final String description,
      final List<NodeRequest> nodes,
      final List<EdgeRequest> edges,
      final List<SupervisorRef> supervisors) {
    this(workflowId, description, nodes, edges, supervisors, null);
  }

  /**
   * A workflow that declares no supervisors.
   *
   * @param workflowId unique identifier for the workflow
   * @param description a human-readable description of the workflow
   * @param nodes the list of nodes in the DAG
   * @param edges the list of edges connecting the nodes
   */
  public WorkflowDefinitionRequest(
      final String workflowId,
      final String description,
      final List<NodeRequest> nodes,
      final List<EdgeRequest> edges) {
    this(workflowId, description, nodes, edges, List.of(), null);
  }

  /** Compact constructor to ensure immutability. */
  public WorkflowDefinitionRequest {
    supervisors = supervisors != null ? List.copyOf(supervisors) : List.of();
    description = description == null || description.isBlank() ? workflowId : description;
    nodes = nodes != null ? List.copyOf(nodes) : List.of();
    edges = edges != null ? List.copyOf(edges) : List.of();
  }

  /**
   * Reads JSON, also of the form before schema version 1 was final: {@code groupColors} beside the
   * nodes and {@code supervisors} for the assignments.
   *
   * @param workflowId the workflow id
   * @param description its description
   * @param nodes its nodes
   * @param edges its edges
   * @param supervisors its assignments
   * @param ui how it is drawn
   * @param admission how its runs are admitted
   * @param durable whether an interrupted run may be resumed
   * @param schemaVersion the version of the format
   * @param groupColors the old place of the group colors
   */
  @JsonCreator
  @SuppressWarnings("PMD.ExcessiveParameterList")
  public WorkflowDefinitionRequest(
      @JsonProperty("workflowId") final String workflowId,
      @JsonProperty("description") final String description,
      @JsonProperty("nodes") final List<NodeRequest> nodes,
      @JsonProperty("edges") final List<EdgeRequest> edges,
      @JsonProperty("assignments") @JsonAlias("supervisors") final List<SupervisorRef> supervisors,
      @JsonProperty("ui") final WorkflowDefinition.@Nullable WorkflowUi ui,
      @JsonProperty("admission") final @Nullable WorkflowAdmission admission,
      @JsonProperty("durable") final @Nullable Boolean durable,
      @JsonProperty("schemaVersion") final @Nullable Integer schemaVersion,
      @JsonProperty("groupColors") final @Nullable Map<String, String> groupColors) {
    this(
        workflowId,
        description,
        nodes,
        edges,
        supervisors,
        ui == null ? WorkflowDefinition.WorkflowUi.of(groupColors) : ui,
        admission,
        durable,
        schemaVersion);
  }

  /**
   * Represents a single step/plugin in the workflow.
   *
   * @param nodeId unique identifier for the node
   * @param type the type of plugin to use
   * @param config configuration for the plugin
   * @param group the stage the node belongs to, for display only; null when undeclared
   * @param ui how the node is drawn, or null
   * @param description what the node does, for display only; null shows the plugin description
   */
  @Schema(description = "A single node in the workflow DAG")
  public record NodeRequest(
      @Schema(description = "Unique ID for the node")
          @NotNull(message = "Node ID cannot be null")
          @NotBlank(message = "Node ID cannot be blank")
          String nodeId,
      @Schema(description = "Plugin type")
          @NotNull(message = "Plugin type cannot be null")
          @NotBlank(message = "Plugin type cannot be blank")
          String type,
      @Schema(description = "Plugin configuration") Map<String, Object> config,
      @Schema(description = "The stage the node belongs to, for display only", nullable = true)
          @Nullable String group,
      @Schema(description = "How the node is drawn; runs do not use it", nullable = true) @Valid
          WorkflowDefinition.@Nullable NodeUi ui,
      @Schema(
              description =
                  "Optional description of what this node does; the UI info button shows it",
              nullable = true)
          @Size(max = 1000, message = "Node description must be at most 1000 characters")
          @Nullable String description) {

    /**
     * A node without group, color or description.
     *
     * @param nodeId unique identifier for the node
     * @param type the type of plugin to use
     * @param config configuration for the plugin
     */
    public NodeRequest(final String nodeId, final String type, final Map<String, Object> config) {
      this(nodeId, type, config, null, (String) null);
    }

    /**
     * A node without a description.
     *
     * @param nodeId unique identifier for the node
     * @param type the type of plugin to use
     * @param config configuration for the plugin
     * @param group the stage of the node, or null
     * @param color palette color of the node, or null for the default look
     */
    public NodeRequest(
        final String nodeId,
        final String type,
        final Map<String, Object> config,
        final @Nullable String group,
        final @Nullable String color) {
      this(nodeId, type, config, group, WorkflowDefinition.NodeUi.of(color), null);
    }

    /** Compact constructor. */
    public NodeRequest {
      config = config != null ? Map.copyOf(config) : Map.of();
    }

    /**
     * Reads JSON, also of the form with {@code color} beside the other fields.
     *
     * @param nodeId the node id
     * @param type its plugin type
     * @param config its plugin configuration
     * @param group its stage
     * @param ui how it is drawn
     * @param description what it does
     * @param color the old place of the color
     */
    @JsonCreator
    public NodeRequest(
        @JsonProperty("nodeId") final String nodeId,
        @JsonProperty("type") final String type,
        @JsonProperty("config") final Map<String, Object> config,
        @JsonProperty("group") final @Nullable String group,
        @JsonProperty("ui") final WorkflowDefinition.@Nullable NodeUi ui,
        @JsonProperty("description") final @Nullable String description,
        @JsonProperty("color") final @Nullable String color) {
      this(
          nodeId,
          type,
          config,
          group,
          ui == null ? WorkflowDefinition.NodeUi.of(color) : ui,
          description);
    }
  }

  /**
   * Represents a connection between two nodes.
   *
   * @param source the source node ID
   * @param target the target node ID
   * @param sourcePort the optional source port; null means "default", "*" every port but "error"
   */
  @Schema(description = "A connection between two nodes")
  public record EdgeRequest(
      @Schema(description = "Source node ID")
          @NotNull(message = "Source node ID cannot be null")
          @NotBlank(message = "Source node ID cannot be blank")
          String source,
      @Schema(description = "Target node ID")
          @NotNull(message = "Target node ID cannot be null")
          @NotBlank(message = "Target node ID cannot be blank")
          String target,
      @Schema(description = "Source port name (optional; omit to route all messages)")
          String sourcePort) {}
}
