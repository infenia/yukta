// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.infenia.yukta.service.review.ControlAwaitingApprovalException;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Result of a workflow or node control action executed via MCP.
 *
 * @param action the action that was executed
 * @param executionId the execution the action targeted, or null for workflow-wide actions
 * @param nodeId the node the action targeted, or null for workflow-level actions
 * @param resultExecutionIds execution IDs produced or affected by the action (e.g. the new
 *     execution ID after a restart, or all stopped execution IDs for stop_all)
 * @param message human-readable summary of the action outcome
 * @param state {@code APPLIED}, or {@code AWAITING_APPROVAL} while an input request decides
 * @param approvalRequestId the input request that decides, while the action waits
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ControlActionResult(
    String action,
    @Nullable String executionId,
    @Nullable String nodeId,
    List<String> resultExecutionIds,
    String message,
    String state,
    @Nullable String approvalRequestId) {

  /** The state of an action that was carried out. */
  private static final String APPLIED = "APPLIED";

  /**
   * An applied action.
   *
   * @param action the action
   * @param executionId the execution, or null
   * @param nodeId the node, or null
   * @param resultExecutionIds the executions produced or affected
   * @param message what happened
   */
  public ControlActionResult(
      final String action,
      @Nullable final String executionId,
      @Nullable final String nodeId,
      final List<String> resultExecutionIds,
      final String message) {
    this(action, executionId, nodeId, resultExecutionIds, message, APPLIED, null);
  }

  /** Compact constructor to ensure immutability. */
  public ControlActionResult {
    resultExecutionIds = resultExecutionIds == null ? List.of() : List.copyOf(resultExecutionIds);
  }

  /**
   * An action held until its input request is approved.
   *
   * @param action the action
   * @param nodeId the node, or null
   * @param held says what it waits for
   * @return the result
   */
  public static ControlActionResult held(
      final String action,
      @Nullable final String nodeId,
      final ControlAwaitingApprovalException held) {
    return new ControlActionResult(
        action,
        held.getExecutionId(),
        nodeId,
        List.of(),
        String.valueOf(held.getMessage()),
        "AWAITING_APPROVAL",
        held.getRequestId());
  }
}
