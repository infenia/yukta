// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.review;

import lombok.Getter;
import org.jspecify.annotations.Nullable;

/**
 * A control command was not applied yet: a supervisor's review wants it approved first, so it is
 * parked and an {@code APPROVAL} input request was raised. Not a failure; REST answers it with
 * {@code 202 Accepted} and the request id, and the command runs once the request is approved.
 */
@Getter
public class ControlAwaitingApprovalException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** The input request that decides. */
  private final String requestId;

  /** The run the command acts on, or {@code null} when it acts on none. */
  @Nullable private final String executionId;

  /**
   * Creates the exception.
   *
   * @param requestId the input request that decides
   * @param reason why approval is needed, safe to show to API clients
   * @param executionId the run the command acts on, or {@code null}
   */
  public ControlAwaitingApprovalException(
      final String requestId, final String reason, @Nullable final String executionId) {
    super("Awaiting approval in input request " + requestId + ": " + reason, null, false, false);
    this.requestId = requestId;
    this.executionId = executionId;
  }
}
