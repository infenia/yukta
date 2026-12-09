// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import com.infenia.yukta.service.supervisor.SupervisorService;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

/**
 * What a supervisor would have done on a past run.
 *
 * @param command the command
 * @param executionId the run it addresses
 * @param nodeId the node, or null
 * @param cause the cause as the audit shows it
 * @param reason the reason it gave, or null
 * @param allowed whether the supervisor's capabilities would let it through
 */
@Schema(description = "What a supervisor would have done on a past run")
public record ReplayDecisionResponse(
    String command,
    String executionId,
    @Nullable String nodeId,
    String cause,
    @Nullable String reason,
    boolean allowed) {

  /**
   * Maps the core type.
   *
   * @param decision the decision
   * @return its wire form
   */
  public static ReplayDecisionResponse from(final SupervisorService.ReplayDecision decision) {
    return new ReplayDecisionResponse(
        decision.command(),
        decision.executionId(),
        decision.nodeId(),
        decision.cause(),
        decision.reason(),
        decision.allowed());
  }
}
