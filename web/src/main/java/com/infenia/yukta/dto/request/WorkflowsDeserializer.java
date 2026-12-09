// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.request;

import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.exc.MismatchedInputException;

/** Reads the workflows of a session: a list, or the older object keyed by workflow id. */
@NoArgsConstructor
public class WorkflowsDeserializer extends ValueDeserializer<List<WorkflowDefinitionRequest>> {

  @Override
  public List<WorkflowDefinitionRequest> deserialize(
      final JsonParser parser, final DeserializationContext context) {
    if (!parser.hasToken(JsonToken.START_OBJECT)) {
      return parser.readValueAs(new TypeReference<>() {});
    }
    final Map<String, WorkflowDefinitionRequest> byId =
        parser.readValueAs(new TypeReference<>() {});
    byId.forEach((id, workflow) -> {
      if (workflow == null || !id.equals(workflow.workflowId())) {
        throw MismatchedInputException.from(
            parser,
            List.class,
            "Each workflows key must equal the workflowId of its definition: " + id);
      }
    });
    return List.copyOf(byId.values());
  }
}
