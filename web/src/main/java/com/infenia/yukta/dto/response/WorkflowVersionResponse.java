// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

/**
 * The saved version a call changed or made current.
 *
 * @param workflowId the workflow
 * @param version the version
 * @param note the note just written, or null for a rollback
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "The saved version a call changed or made current")
public record WorkflowVersionResponse(
    String workflowId, String version, @Schema(nullable = true) @Nullable String note) {}
