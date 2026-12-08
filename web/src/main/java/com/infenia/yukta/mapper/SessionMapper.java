// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mapper;

import com.infenia.yukta.dto.request.ConfigRequest;
import com.infenia.yukta.dto.request.WorkflowDefinitionRequest;
import com.infenia.yukta.dto.response.SessionDetails;
import com.infenia.yukta.dto.response.SessionListItem;
import com.infenia.yukta.model.session.SessionConfigData;
import com.infenia.yukta.model.session.SessionConfigResponse;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.model.workflow.WorkflowDefinition.Edge;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** MapStruct mapper for converting between web DTOs and core domain session models. */
@Mapper(componentModel = "spring")
@SuppressWarnings("PMD.AvoidDuplicateLiterals") // mapping targets
public interface SessionMapper {

  /**
   * Map web ConfigRequest DTO to core SessionConfigData domain model.
   *
   * @param configRequest the web request DTO
   * @return the core domain model
   */
  @Mapping(target = "supervisors", expression = "java(configRequest.supervisors())")
  SessionConfigData configRequestToSessionConfigData(ConfigRequest configRequest);

  /**
   * Map workflow definition request to domain model.
   *
   * @param request the workflow definition request
   * @return the domain model
   */
  @Mapping(target = "supervisors", expression = "java(request.supervisors())")
  WorkflowDefinition workflowDefinitionRequestToWorkflowDefinition(
      WorkflowDefinitionRequest request);

  /**
   * Map edge request to domain edge, applying default sourcePort value if null.
   *
   * @param edgeRequest the edge request
   * @return the domain edge with default sourcePort if necessary
   */
  @Mapping(target = "sourcePort", source = "sourcePort", defaultValue = "default")
  Edge edgeRequestToEdge(WorkflowDefinitionRequest.EdgeRequest edgeRequest);

  /**
   * Map session configuration response to a lean session list item for table display.
   *
   * <p>Extracts tags from the map (using keys only) and counts workflows, omitting full workflow
   * bodies.
   *
   * @param response the full session configuration response
   * @return a lean session list item suitable for tables/lists
   */
  @Mapping(target = "tags", expression = "java(java.util.List.copyOf(response.tags().keySet()))")
  @Mapping(target = "workflowCount", expression = "java(response.workflows().size())")
  @Mapping(target = "lastRun", ignore = true)
  SessionListItem sessionConfigResponseToSessionListItem(SessionConfigResponse response);

  /**
   * Map a session summary to a list row (the newest run is added by the controller).
   *
   * @param summary the summary
   * @return the row
   */
  @Mapping(target = "tags", expression = "java(java.util.List.copyOf(summary.tags().keySet()))")
  @Mapping(target = "lastRun", ignore = true)
  SessionListItem summaryToSessionListItem(com.infenia.yukta.model.session.SessionSummary summary);

  /**
   * Map session configuration response to session details for the detail page.
   *
   * <p>Extracts all metadata (name, description, initiator, tags, projectPath) and workflow IDs
   * from the configuration.
   *
   * @param response the full session configuration response
   * @return session details including metadata and workflow IDs
   */
  @Mapping(target = "tags", expression = "java(java.util.List.copyOf(response.tags().keySet()))")
  @Mapping(
      target = "workflowIds",
      expression = "java(java.util.List.copyOf(response.workflows().keySet()))")
  SessionDetails sessionConfigResponseToSessionDetails(SessionConfigResponse response);

  /**
   * The workflows of a session by id, the form core keeps.
   *
   * @param workflows the workflows, with distinct ids
   * @return the definitions by workflow id
   */
  default Map<String, WorkflowDefinition> byId(final List<WorkflowDefinitionRequest> workflows) {
    return workflows.stream()
        .map(this::workflowDefinitionRequestToWorkflowDefinition)
        .collect(Collectors.toMap(WorkflowDefinition::workflowId, Function.identity()));
  }

  /**
   * A session in the form it is saved with, so a client can change it and send it back.
   *
   * @param config the session
   * @return its wire form, workflows by id
   */
  @Mapping(target = "supervisors", expression = "java(config.supervisors())")
  ConfigRequest toConfig(SessionConfigResponse config);

  /**
   * A workflow in the form it is saved with.
   *
   * @param definition the workflow
   * @return its wire form
   */
  @Mapping(target = "supervisors", expression = "java(definition.supervisors())")
  WorkflowDefinitionRequest toWorkflow(WorkflowDefinition definition);

  /**
   * The workflows of a session in the order of their ids.
   *
   * @param workflows the definitions by workflow id
   * @return their wire form
   */
  default List<WorkflowDefinitionRequest> inOrder(final Map<String, WorkflowDefinition> workflows) {
    return workflows.values().stream()
        .sorted(Comparator.comparing(WorkflowDefinition::workflowId))
        .map(this::toWorkflow)
        .toList();
  }
}
