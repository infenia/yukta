// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * How many notifications were marked read.
 *
 * @param marked the count
 */
@Schema(description = "How many notifications were marked read")
public record MarkedReadResponse(int marked) {}
