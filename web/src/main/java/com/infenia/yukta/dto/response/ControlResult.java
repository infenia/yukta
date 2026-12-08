// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

/**
 * What became of a control command.
 *
 * @param executionId the run it acts on; for an applied restart, retry or recover the new run; null
 *     when a held command acts on no run
 * @param state whether it was applied or waits for approval
 * @param approvalRequestId the input request that decides, while it waits
 */
@Schema(description = "What became of a control command")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ControlResult(
    @Schema(
            description =
                "The run the command acts on; for an applied restart, retry or recover the new run")
        @Nullable String executionId,
    @Schema(description = "Whether it was applied, or waits for approval (status 202)") State state,
    @Schema(description = "The input request that decides, while the command waits")
        @Nullable String approvalRequestId) {

  /** The state of a command. */
  public enum State {
    /** It was carried out. */
    APPLIED,
    /** It runs once its input request is approved. */
    AWAITING_APPROVAL
  }

  /**
   * An applied command.
   *
   * @param executionId the run
   * @return the result
   */
  public static ControlResult applied(final String executionId) {
    return new ControlResult(executionId, State.APPLIED, null);
  }
}
