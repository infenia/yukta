// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.infenia.yukta.service.control.StartOptions;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.Map;

/**
 * Request object for starting a workflow.
 *
 * @param payload optional trigger payload, read by the workflow's trigger node (e.g. a chat
 *     message); an absent payload is treated as empty
 * @param initiator optional name of who or what starts the run (for example {@code yk check} or
 *     {@code schedule}); without one, the name of the API key that made the request is used
 * @param options optional queue priority and workflow version; ADMIN keys only
 */
@Schema(description = "Request object for starting a workflow")
@JsonIgnoreProperties(ignoreUnknown = true)
public record WorkflowStartRequest(
    @Schema(description = "Optional trigger payload passed to the workflow's trigger node")
        Map<String, Object> payload,
    @Schema(
            description =
                "Optional name of who or what starts the run; shown as the run's initiator."
                    + " Defaults to the name of the API key.",
            example = "yk check",
            maxLength = 64)
        @Size(max = 64)
        String initiator,
    @Schema(
            description =
                "Optional queue priority (higher first) and saved workflow version to run."
                    + " Answers 403 unless the key has the ADMIN role.")
        @Valid
        StartOptions options) {

  /** Normalizes an absent payload to empty and defensively copies it. */
  public WorkflowStartRequest {
    payload = payload == null ? Map.of() : Map.copyOf(payload);
  }
}
