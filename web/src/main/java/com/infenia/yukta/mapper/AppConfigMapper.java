// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mapper;

import com.infenia.yukta.dto.request.ConfigRequest;
import com.infenia.yukta.dto.request.WorkflowDefinitionRequest;
import com.infenia.yukta.dto.request.WorkflowDefinitionRequest.EdgeRequest;
import com.infenia.yukta.dto.request.WorkflowDefinitionRequest.NodeRequest;
import com.infenia.yukta.model.session.SessionConfigData;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import com.infenia.yukta.model.workflow.WorkflowDefinition.Edge;
import com.infenia.yukta.model.workflow.WorkflowDefinition.Node;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Mapper for converting between API DTOs and internal domain models. */
@Mapper(componentModel = "spring")
public interface AppConfigMapper {

  /**
   * Map ConfigRequest to SessionConfigData.
   *
   * @param request the config request
   * @return the session config data
   */
  @Mapping(target = "supervisors", expression = "java(request.supervisors())")
  SessionConfigData toData(ConfigRequest request);

  /**
   * Map WorkflowDefinitionRequest to WorkflowDefinition.
   *
   * @param request the workflow definition request
   * @return the workflow definition
   */
  @Mapping(target = "supervisors", expression = "java(request.supervisors())")
  @Mapping(target = "ui", expression = "java(request.ui())")
  @Mapping(target = "admission", expression = "java(request.admission())")
  @Mapping(target = "durable", expression = "java(request.durable())")
  WorkflowDefinition toWorkflowDefinition(WorkflowDefinitionRequest request);

  /**
   * Map NodeRequest to Node.
   *
   * @param nodeRequest the node request
   * @return the node
   */
  Node toNode(NodeRequest nodeRequest);

  /**
   * Map EdgeRequest to Edge, defaulting a missing sourcePort like {@link SessionMapper} does.
   *
   * @param edgeRequest the edge request
   * @return the edge
   */
  @Mapping(target = "sourcePort", source = "sourcePort", defaultValue = "default")
  Edge toEdge(EdgeRequest edgeRequest);

  /**
   * The workflows of a session by id, the form core keeps.
   *
   * @param workflows the workflows, with distinct ids
   * @return the definitions by workflow id
   */
  default Map<String, WorkflowDefinition> byId(final List<WorkflowDefinitionRequest> workflows) {
    return workflows.stream()
        .map(this::toWorkflowDefinition)
        .collect(Collectors.toMap(WorkflowDefinition::workflowId, Function.identity()));
  }
}
