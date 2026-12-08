// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import com.infenia.yukta.plugin.input.InputOption;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.plugin.input.TimeoutAction;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What a review asks for when a command may run only once someone approves it: the server parks the
 * command and raises an {@code APPROVAL} input request with these settings.
 *
 * @param risk who may approve; {@code HIGH} (the default) is a human only
 * @param routeName the route of the request, or {@code null} for the default route
 * @param ttl how long the request waits, or {@code null} for {@code yukta.control.approval.ttl};
 *     never longer than {@code yukta.input.max-ttl}
 * @param onTimeout what happens when nobody answers in time; {@link TimeoutAction#FAIL} (the
 *     default) drops the command
 * @param defaultDecision {@link InputOption#APPROVE} or {@link InputOption#REJECT}, what {@link
 *     TimeoutAction#USE_DEFAULT} decides; only a {@code LOW} risk may be approved by a timeout
 * @since 0.1.0
 */
public record ApprovalNeed(
    InputRisk risk,
    @Nullable String routeName,
    @Nullable Duration ttl,
    TimeoutAction onTimeout,
    @Nullable String defaultDecision) {

  /** The form of a route name, as an input request takes it. */
  private static final Pattern ROUTE_NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");

  /** The default: HIGH risk, the default route and the configured time to live. */
  public static final ApprovalNeed DEFAULT = new ApprovalNeed(InputRisk.HIGH, null, null);

  /**
   * Checks the settings.
   *
   * @param risk who may approve; {@code null} means {@code HIGH}
   * @param routeName the route, or {@code null}
   * @param ttl the time to live, or {@code null}
   * @param onTimeout what a timeout does; {@code null} means {@code FAIL}
   * @param defaultDecision what {@code USE_DEFAULT} decides, or {@code null}
   * @throws IllegalArgumentException if the route name is not a valid name, the ttl is not
   *     positive, or the default decision does not fit the timeout action and the risk
   */
  public ApprovalNeed {
    risk = risk == null ? InputRisk.HIGH : risk;
    onTimeout = onTimeout == null ? TimeoutAction.FAIL : onTimeout;
    if (routeName != null && !ROUTE_NAME.matcher(routeName).matches()) {
      throw new IllegalArgumentException("routeName must match [A-Za-z0-9._-]{1,64}");
    }
    if (ttl != null && (ttl.isZero() || ttl.isNegative())) {
      throw new IllegalArgumentException("ttl must be positive");
    }
    if (onTimeout == TimeoutAction.USE_DEFAULT) {
      checkDefault(risk, defaultDecision);
    } else if (defaultDecision != null) {
      throw new IllegalArgumentException("defaultDecision needs onTimeout USE_DEFAULT");
    }
  }

  /**
   * An approval that drops the command when nobody answers in time.
   *
   * @param risk who may approve; {@code null} means {@code HIGH}
   * @param routeName the route, or {@code null}
   * @param ttl the time to live, or {@code null}
   */
  public ApprovalNeed(
      final @Nullable InputRisk risk,
      final @Nullable String routeName,
      final @Nullable Duration ttl) {
    this(risk, routeName, ttl, TimeoutAction.FAIL, null);
  }

  private static void checkDefault(final InputRisk risk, final @Nullable String decision) {
    if (InputOption.APPROVE.equals(decision)) {
      if (risk != InputRisk.LOW) {
        throw new IllegalArgumentException("Only a LOW risk may be approved by a timeout");
      }
    } else if (!InputOption.REJECT.equals(decision)) {
      throw new IllegalArgumentException(
          "USE_DEFAULT needs a defaultDecision of approve or reject");
    }
  }

  /**
   * Reads the wire form ({@code approval} of a verdict): {@code risk}, {@code route}, {@code
   * ttlSeconds}, {@code onTimeout} and {@code defaultDecision}, all optional.
   *
   * @param wire the object, or {@code null}
   * @return the need, or {@code null} for {@code null}
   * @throws IllegalArgumentException if a value is not valid
   */
  public static @Nullable ApprovalNeed fromWire(final @Nullable Map<?, ?> wire) {
    if (wire == null) {
      return null;
    }
    final String risk = text(wire, "risk");
    final String action = text(wire, "onTimeout");
    final Object seconds = wire.get("ttlSeconds");
    if (seconds != null && !(seconds instanceof Number)) {
      throw new IllegalArgumentException("ttlSeconds must be a number");
    }
    return new ApprovalNeed(
        risk == null ? InputRisk.HIGH : InputRisk.valueOf(risk.toUpperCase(Locale.ROOT)),
        text(wire, "route"),
        seconds == null ? null : Duration.ofSeconds(((Number) seconds).longValue()),
        action == null
            ? TimeoutAction.FAIL
            : TimeoutAction.valueOf(action.toUpperCase(Locale.ROOT)),
        text(wire, "defaultDecision"));
  }

  private static @Nullable String text(final Map<?, ?> wire, final String key) {
    final Object value = wire.get(key);
    if (value == null || value instanceof String) {
      return (String) value;
    }
    throw new IllegalArgumentException(key + " must be text");
  }
}
