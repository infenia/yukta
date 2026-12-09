// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.workflow;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.infenia.yukta.model.supervisor.SupervisorRef;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Defines a Directed Acyclic Graph (DAG) of plugins for execution.
 *
 * @param workflowId unique identifier for the workflow
 * @param description a human-readable description of the workflow
 * @param nodes the list of nodes in the DAG
 * @param edges the list of edges connecting the nodes
 * @param supervisors the supervisors declared for this workflow, attached when it is saved
 * @param ui how the workflow is drawn, or null
 * @param admission how runs are admitted on top of the server's limits, or null for nothing more
 * @param durable whether an interrupted run may be resumed; null means yes
 * @param schemaVersion the version of this document's format; absent counts as {@value
 *     #SCHEMA_VERSION}, a later one is refused
 */
@Schema(description = "Definition of a reactive workflow DAG")
@JsonPropertyOrder("schemaVersion")
public record WorkflowDefinition(
    @Schema(description = "Unique workflow identifier")
        @NotBlank(message = "Workflow ID is mandatory")
        String workflowId,
    @Schema(
            description = "A human-readable description of the workflow",
            example = "Nightly report")
        @NotBlank(message = "Workflow description is mandatory")
        @Size(max = 256, message = "Workflow description must be at most 256 characters")
        String description,
    @Schema(description = "Nodes in the workflow")
        @NotNull(message = "Nodes list cannot be null")
        @Size(
            min = 1,
            max = 500,
            message = "Workflow must contain at least one node and at most 500 nodes")
        List<@Valid @NotNull(message = "Node cannot be null") Node> nodes,
    @Schema(description = "Edges connecting the nodes")
        @NotNull(message = "Edges list cannot be null")
        @Size(max = 2000, message = "Workflow is too large: at most 2000 edges")
        List<@Valid @NotNull(message = "Edge cannot be null") Edge> edges,
    @Schema(
            requiredMode = Schema.RequiredMode.NOT_REQUIRED,
            description = "What supervisors own in this workflow; assigned when it is saved")
        @JsonProperty("assignments")
        @JsonAlias("supervisors")
        @Size(max = 20, message = "A workflow declares at most 20 assignments")
        List<@Valid @NotNull(message = "Assignment cannot be null") SupervisorRef> supervisors,
    @Schema(
            requiredMode = Schema.RequiredMode.NOT_REQUIRED,
            description = "How the workflow is drawn; runs do not use it",
            nullable = true)
        @Valid
        @Nullable WorkflowUi ui,
    @Schema(
            requiredMode = Schema.RequiredMode.NOT_REQUIRED,
            description = "How runs are admitted on top of the server's limits",
            nullable = true)
        @Valid
        @Nullable WorkflowAdmission admission,
    @Schema(
            requiredMode = Schema.RequiredMode.NOT_REQUIRED,
            description =
                "Whether an interrupted run of this workflow may be resumed after a restart"
                    + " (default true); false for a workflow that must not run twice",
            nullable = true)
        @Nullable Boolean durable,
    @Schema(
            requiredMode = Schema.RequiredMode.NOT_REQUIRED,
            description =
                "Version of the definition format; absent counts as 1, a later one is refused",
            example = "1")
        @Nullable Integer schemaVersion) {

  /** The definition format this server reads and writes. */
  public static final int SCHEMA_VERSION = 1;

  private static final String KIND = "workflow definition";

  /** Compact constructor to ensure immutability. */
  public WorkflowDefinition {
    // ponytail: no format change yet, so nothing to upgrade; the first v2 adds a JSON-tree step
    // before binding (ADR 0014 D3) and widens this check.
    if (schemaVersion != null && schemaVersion != SCHEMA_VERSION) {
      throw new UnsupportedSchemaVersionException(KIND, schemaVersion, SCHEMA_VERSION);
    }
    schemaVersion = SCHEMA_VERSION;
    nodes = nodes != null ? List.copyOf(nodes) : List.of();
    edges = edges != null ? List.copyOf(edges) : List.of();
    supervisors = supervisors != null ? List.copyOf(supervisors) : List.of();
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
  public WorkflowDefinition(
      @JsonProperty("workflowId") final String workflowId,
      @JsonProperty("description") final String description,
      @JsonProperty("nodes") final List<Node> nodes,
      @JsonProperty("edges") final List<Edge> edges,
      @JsonProperty("assignments") @JsonAlias("supervisors") final List<SupervisorRef> supervisors,
      @JsonProperty("ui") final @Nullable WorkflowUi ui,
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
        ui == null ? WorkflowUi.of(groupColors) : ui,
        admission,
        durable,
        schemaVersion);
  }

  /**
   * A definition whose runs are durable as the server is.
   *
   * @param workflowId unique identifier for the workflow
   * @param description a human-readable description of the workflow
   * @param nodes the list of nodes in the DAG
   * @param edges the list of edges connecting the nodes
   * @param supervisors the supervisors declared for this workflow
   * @param groupColors the palette color of a group (by group name), for display only
   * @param admission how runs are admitted on top of the server's limits, or null for nothing more
   */
  public WorkflowDefinition(
      final String workflowId,
      final String description,
      final List<Node> nodes,
      final List<Edge> edges,
      final List<SupervisorRef> supervisors,
      final Map<String, String> groupColors,
      @Nullable final WorkflowAdmission admission) {
    this(
        workflowId,
        description,
        nodes,
        edges,
        supervisors,
        WorkflowUi.of(groupColors),
        admission,
        null,
        null);
  }

  /**
   * A definition without admission settings.
   *
   * @param workflowId unique identifier for the workflow
   * @param description a human-readable description of the workflow
   * @param nodes the list of nodes in the DAG
   * @param edges the list of edges connecting the nodes
   * @param supervisors the supervisors declared for this workflow
   * @param groupColors the palette color of a group (by group name), for display only
   */
  public WorkflowDefinition(
      final String workflowId,
      final String description,
      final List<Node> nodes,
      final List<Edge> edges,
      final List<SupervisorRef> supervisors,
      final Map<String, String> groupColors) {
    this(workflowId, description, nodes, edges, supervisors, groupColors, null);
  }

  /**
   * How a workflow is drawn.
   *
   * @param groupColors palette color of a group, by group name
   */
  @Schema(description = "How a workflow is drawn")
  public record WorkflowUi(
      @Schema(
              description =
                  "Palette color of a group by group name: "
                      + Palette.NAMES
                      + ". Groups without an entry keep the default look")
          @Size(max = 500, message = "At most 500 group colors")
          Map<@NotBlank String, @Pattern(regexp = Palette.REGEX, message = Palette.MESSAGE) String>
              groupColors) {

    /** Keeps an immutable copy of the colors. */
    public WorkflowUi {
      groupColors = groupColors != null ? Map.copyOf(groupColors) : Map.of();
    }

    /**
     * The drawing of a workflow with these group colors.
     *
     * @param groupColors the colors, or null
     * @return the drawing, or null when there are none
     */
    @SuppressWarnings("PMD.ShortMethodName")
    public static @Nullable WorkflowUi of(final @Nullable Map<String, String> groupColors) {
      return groupColors == null || groupColors.isEmpty() ? null : new WorkflowUi(groupColors);
    }
  }

  /**
   * How a node is drawn.
   *
   * @param color palette color of the node, or null for the default look
   */
  @Schema(description = "How a node is drawn")
  public record NodeUi(
      @Schema(
              requiredMode = Schema.RequiredMode.NOT_REQUIRED,
              description = "Palette color of the node: " + Palette.NAMES,
              nullable = true)
          @Pattern(regexp = Palette.REGEX, message = Palette.MESSAGE)
          @Nullable String color) {

    /**
     * The drawing of a node with this color.
     *
     * @param color palette color of the node, or null for the default look
     * @return the drawing, or null when there is no color
     */
    @SuppressWarnings("PMD.ShortMethodName")
    public static @Nullable NodeUi of(final @Nullable String color) {
      return color == null ? null : new NodeUi(color);
    }
  }

  /** The display colors a node or a group may take: named, so no workflow meaning is implied. */
  public static final class Palette {
    /** The palette names, as shown in the schema. */
    public static final String NAMES = "teal, sky, violet, magenta, stone";

    /** Regex of the palette names. */
    public static final String REGEX = "teal|sky|violet|magenta|stone";

    /** Validation message for a name outside the palette. */
    public static final String MESSAGE = "Color must be one of: " + NAMES;

    private Palette() {}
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
  public record Node(
      @Schema(description = "Unique ID for the node")
          @NotNull(message = "Node ID cannot be null")
          @NotBlank(message = "Node ID cannot be blank")
          String nodeId,
      @Schema(description = "Plugin type")
          @NotNull(message = "Plugin type cannot be null")
          @NotBlank(message = "Plugin type cannot be blank")
          String type,
      @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, description = "Plugin configuration")
          Map<String, Object> config,
      @Schema(
              requiredMode = Schema.RequiredMode.NOT_REQUIRED,
              description =
                  "The stage the node belongs to, for display only: the UI groups nodes of one"
                      + " stage. Without it, nodes group by node-ID prefix (before the first dot)",
              nullable = true)
          @Nullable String group,
      @Schema(
              requiredMode = Schema.RequiredMode.NOT_REQUIRED,
              description = "How the node is drawn; runs do not use it",
              nullable = true)
          @Valid
          @Nullable NodeUi ui,
      @Schema(
              requiredMode = Schema.RequiredMode.NOT_REQUIRED,
              description =
                  "Optional description of what this node does; the UI info button shows it."
                      + " Without it, the plugin description is shown",
              nullable = true)
          @Size(max = 1000, message = "Node description must be at most 1000 characters")
          @Nullable String description) {

    /** A node without a description. */
    public Node(
        final String nodeId,
        final String type,
        final Map<String, Object> config,
        final @Nullable String group,
        final @Nullable String color) {
      this(nodeId, type, config, group, NodeUi.of(color), null);
    }

    /** Compact constructor. */
    public Node {
      config = config != null ? Map.copyOf(config) : Map.of();
      description = nullIfBlank(description);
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
    public Node(
        @JsonProperty("nodeId") final String nodeId,
        @JsonProperty("type") final String type,
        @JsonProperty("config") final Map<String, Object> config,
        @JsonProperty("group") final @Nullable String group,
        @JsonProperty("ui") final @Nullable NodeUi ui,
        @JsonProperty("description") final @Nullable String description,
        @JsonProperty("color") final @Nullable String color) {
      this(nodeId, type, config, group, ui == null ? NodeUi.of(color) : ui, description);
    }

    private static @Nullable String nullIfBlank(final @Nullable String value) {
      return value == null || value.isBlank() ? null : value;
    }
  }

  /**
   * Represents a connection between two nodes.
   *
   * @param source the source node ID
   * @param target the target node ID
   * @param sourcePort the optional source port; null means route all messages from source to target
   */
  @Schema(description = "A connection between two nodes")
  public record Edge(
      @Schema(description = "Source node ID")
          @NotNull(message = "Source node ID cannot be null")
          @NotBlank(message = "Source node ID cannot be blank")
          String source,
      @Schema(description = "Target node ID")
          @NotNull(message = "Target node ID cannot be null")
          @NotBlank(message = "Target node ID cannot be blank")
          String target,
      @Schema(
              requiredMode = Schema.RequiredMode.NOT_REQUIRED,
              description = "Source port name (optional; omit to route all messages)",
              nullable = true)
          @Nullable String sourcePort) {}
}
