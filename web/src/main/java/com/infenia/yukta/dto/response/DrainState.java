// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Whether the server refuses new runs, and what is left.
 *
 * @param draining whether new starts are refused
 * @param running runs in progress
 * @param queued runs that wait
 * @param idle true once nothing runs or waits
 */
@Schema(description = "Whether the server refuses new runs, and what is left")
public record DrainState(boolean draining, int running, int queued, boolean idle) {}
