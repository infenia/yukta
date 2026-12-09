// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

/**
 * What became of one directive against one target. An engine gets it as a {@link Signal.Result}.
 * New values may be added within a contract major version: treat one you do not know as {@link
 * #REJECTED}.
 *
 * @since 0.1.0
 */
public enum Outcome {

  /** Done. */
  APPLIED,

  /** The target does not exist. */
  NOT_FOUND,

  /** The supervisor does not own the target. */
  NOT_OWNED,

  /** The precondition ({@code ifStatus}) did not match. */
  PRECONDITION_FAILED,

  /** Nothing to do: the target is already in the wanted state. */
  ALREADY_IN_STATE,

  /**
   * Refused: not allowed, no reason for an initiative, a repeated answer, or the command failed.
   */
  REJECTED,

  /** Refused for now: a rate limit, the initiative limit or turning one target around too often. */
  RATE_LIMITED,

  /** Recorded only: the supervisor is in dry run. */
  DRY_RUN,

  /** Held until a parent or a person approves it. */
  AWAITING_APPROVAL
}
