// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

/**
 * How several deciders are asked and when they have decided.
 *
 * @since 0.1.0
 */
public enum VotingMode {

  /** Ask in order; the first answer decides; a silent one passes it on. Delegation only. */
  ORDERED,

  /** Ask all at once; the first answer decides. */
  FIRST,

  /** Ask all at once; a set number of equal decisions wins. Tiers of an input route only. */
  QUORUM,

  /** Ask all at once; all must agree. */
  UNANIMOUS
}
