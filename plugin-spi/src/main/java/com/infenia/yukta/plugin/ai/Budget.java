// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.ai;

import org.jspecify.annotations.Nullable;

/**
 * What the model and tool calls of one run may use. A {@code null} limit is no limit.
 *
 * @param maxTokens most tokens, input plus output
 * @param maxCost most cost, in the currency of the configured prices
 * @param maxCalls most calls
 * @param agent the agent whose use is counted apart from the rest of the run, or {@code null}
 * @param hardStop whether a used-up budget ends the run instead of failing the message
 * @since 0.1.0
 */
public record Budget(
    @Nullable Long maxTokens,
    @Nullable Double maxCost,
    @Nullable Long maxCalls,
    @Nullable String agent,
    boolean hardStop) {}
