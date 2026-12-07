// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

/**
 * A supervisor whose engine hears what became of its commands. The host calls it once per command
 * and target, after the command was checked and applied or refused.
 */
@FunctionalInterface
public interface OutcomeAware {

  /**
   * Passes a result to the engine.
   *
   * @param result what became of one command
   */
  void outcome(Signal.Result result);
}
