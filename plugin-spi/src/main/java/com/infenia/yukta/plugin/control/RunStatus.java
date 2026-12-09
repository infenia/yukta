// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Status of a run and of each of its nodes.
 *
 * @since 0.1.0
 */
public enum RunStatus {
  PENDING,
  /** The run waits for a free execution slot (see the execution scheduler). */
  QUEUED,
  RUNNING,
  SUCCEEDED,
  FAILED,
  /** Ended by a stop, or a node cancelled before it finished (a timeout, a failing sibling). */
  CANCELLED,
  /** The node's idle timeout expired. */
  TIMED_OUT,
  /** The node never ran because the run finished without giving it input. */
  SKIPPED,
  /** The node never ran because the run failed before it got input. */
  UPSTREAM_FAILED,
  /** The run was interrupted by a crash or restart of the server and never finished. */
  ABORTED;

  /**
   * Check if this status is a terminal state.
   *
   * @return true for every status except PENDING, QUEUED and RUNNING
   */
  public boolean isTerminal() {
    return this != PENDING && this != QUEUED && this != RUNNING;
  }

  /**
   * Check whether a status given by name is terminal.
   *
   * @param name a status name, possibly null or not a {@code RunStatus}
   * @return true if it names a terminal status; false for non-terminal or unknown names
   */
  public static boolean isTerminalName(final @Nullable String name) {
    return Arrays.stream(values()).anyMatch(s -> s.name().equals(name) && s.isTerminal());
  }

  /**
   * The status a caller names.
   *
   * @param name the name, in any case
   * @return the status
   * @throws IllegalArgumentException if the name is unknown; the message lists the names
   */
  public static RunStatus named(final String name) {
    try {
      return valueOf(name.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "Unknown status '" + name + "'; use one of " + List.of(values()), e);
    }
  }

  /**
   * The present name of a status in stored data, which may hold a name from before 1.0.0-beta.
   *
   * @param stored the stored text, or null
   * @return the present name; any other text unchanged
   */
  public static @Nullable String renamed(final @Nullable String stored) {
    return switch (stored) {
      case "SUCCESS" -> SUCCEEDED.name();
      case "FAILURE" -> FAILED.name();
      case "STOPPED" -> CANCELLED.name();
      case null, default -> stored;
    };
  }
}
