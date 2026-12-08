// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;

/**
 * Result of starting a workflow execution via MCP.
 *
 * @param executionId the unique identifier of the execution
 * @param reply what the run's REPLY terminal answered, when the call waited and it came in time
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WorkflowStartResult(String executionId, @Nullable Object reply) {}
