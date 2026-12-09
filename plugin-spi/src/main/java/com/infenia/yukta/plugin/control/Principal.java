// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.infenia.yukta.plugin.input.InputLimits;
import java.util.Objects;

/**
 * Who did something: sent a command or answered a request.
 *
 * @param kind what kind of sender it is
 * @param id the supervisor id, the API key name, the external tier, or {@code system}
 * @since 0.1.0
 */
public record Principal(@JsonAlias("type") Kind kind, String id) {

  /** The server itself, such as for a default decision taken at a timeout. */
  public static final Principal SYSTEM = new Principal(Kind.SYSTEM, "system");

  /** The kinds of principal. */
  public enum Kind {

    /** A supervisor, rule driven, model driven or a workflow. */
    SUPERVISOR,

    /** A person, known by the API key they used. */
    HUMAN,

    /** An external system or agent, such as one that answered through a tier's one-time token. */
    EXTERNAL,

    /** The server itself. */
    SYSTEM
  }

  /**
   * Checks both parts.
   *
   * @param kind the kind
   * @param id the id
   */
  public Principal {
    Objects.requireNonNull(kind, "kind");
    InputLimits.requireId("principal id", id);
  }
}
