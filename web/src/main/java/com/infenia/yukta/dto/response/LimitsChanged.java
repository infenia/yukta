// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The execution limits just set; 0 means unlimited.
 *
 * @param maxConcurrent most runs at once
 * @param maxPerWorkflow most runs of one workflow at once
 */
@Schema(description = "The execution limits just set; 0 means unlimited")
public record LimitsChanged(int maxConcurrent, int maxPerWorkflow) {}
