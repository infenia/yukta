// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.dto;

import com.infenia.yukta.model.session.SessionConfigData;
import com.infenia.yukta.model.supervisor.SupervisorRef;
import com.infenia.yukta.model.workflow.WorkflowDefinition;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A session as {@code create_session} takes it, the form REST takes too.
 *
 * @param sessionId the session id
 * @param name its name
 * @param description what it is for
 * @param initiator who creates it
 * @param tags its tags
 * @param projectPath its working directory
 * @param workflows its workflows, each with its own workflowId
 * @param assignments what supervisors own in the whole session
 */
@SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "a tool input, read once by toData")
public record SessionDefinition(
    String sessionId,
    String name,
    String description,
    String initiator,
    @Nullable Map<String, String> tags,
    String projectPath,
    List<WorkflowDefinition> workflows,
    @Nullable List<SupervisorRef> assignments) {

  /**
   * The form core keeps.
   *
   * @return the session with its workflows by id
   * @throws IllegalArgumentException if two workflows have the same id
   */
  @SuppressWarnings("PMD.UseConcurrentHashMap") // keeps the order of the list
  public SessionConfigData toData() {
    final Map<String, WorkflowDefinition> byId = new LinkedHashMap<>();
    for (final WorkflowDefinition workflow :
        workflows == null ? List.<WorkflowDefinition>of() : workflows) {
      if (byId.put(workflow.workflowId(), workflow) != null) {
        throw new IllegalArgumentException(
            "Two workflows have the workflowId " + workflow.workflowId());
      }
    }
    return new SessionConfigData(
        sessionId, name, description, initiator, tags, projectPath, byId, assignments);
  }
}
