// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.execution;

import com.infenia.yukta.plugin.control.RunStatus;

/**
 * What an operator last did to one node of a run. Reported next to its {@link RunStatus}, never
 * instead of it.
 */
public enum NodeControlState {
  PAUSED,
  RESUMED,
  STEP_MODE_ENABLED,
  /** Let one message pass; the node is still in step mode. */
  STEPPED,
  STEP_MODE_DISABLED,
  STOPPED
}
