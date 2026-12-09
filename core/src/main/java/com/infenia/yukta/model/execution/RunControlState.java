// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.execution;

import com.infenia.yukta.plugin.control.RunStatus;

/**
 * What an operator last did to a run as a whole. Reported next to its {@link RunStatus}, never
 * instead of it.
 */
public enum RunControlState {
  PAUSED,
  RESUMED,
  /** A stop lets the work in flight finish. */
  STOPPING
}
