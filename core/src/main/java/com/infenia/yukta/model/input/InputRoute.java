// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.input;

import com.infenia.yukta.plugin.control.Principal;
import com.infenia.yukta.plugin.control.VotingMode;
import com.infenia.yukta.plugin.input.TimeoutAction;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Where a request goes and in which order: tiers of responders, each with its own timeout, and what
 * happens when the last one gives up.
 *
 * @param name the route name
 * @param tiers the tiers in order, at least one
 * @param onFinalTimeout what happens when the last tier times out; {@code ESCALATE} adds a last
 *     tier of operators, {@code null} follows the request's own {@code onTimeout}
 * @since 0.1.0-alpha.4
 */
@SuppressWarnings("PMD.NullAssignment") // null is the documented "the request decides"
public record InputRoute(String name, List<Tier> tiers, @Nullable TimeoutAction onFinalTimeout) {

  /** The tier a route ends with when its final action is to escalate. */
  private static final Tier OPERATORS =
      new Tier(
          "operators",
          List.of("role:OPERATOR"),
          null,
          VotingMode.FIRST,
          0,
          0,
          Principal.Kind.HUMAN,
          null);

  /**
   * Checks the route.
   *
   * @param name the route name
   * @param tiers the tiers
   * @param onFinalTimeout the final action, or {@code null}
   */
  public InputRoute {
    Objects.requireNonNull(name, "name");
    if (tiers == null || tiers.isEmpty()) {
      throw new IllegalArgumentException("Route " + name + " needs at least one tier");
    }
    if (onFinalTimeout == TimeoutAction.ESCALATE) {
      // the operators become the last tier; after them the request's own onTimeout applies
      tiers = Stream.concat(tiers.stream(), Stream.of(OPERATORS)).toList();
      onFinalTimeout = null;
    }
    tiers = List.copyOf(tiers);
    final Tier last = tiers.getLast();
    if (last.type() != Principal.Kind.HUMAN && onFinalTimeout == null) {
      throw new IllegalArgumentException(
          "Route "
              + name
              + ": the last tier must be of type HUMAN or the route needs on-final-timeout");
    }
  }
}
