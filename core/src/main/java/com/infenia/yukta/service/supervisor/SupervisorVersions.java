// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor;

import com.infenia.yukta.plugin.control.Supervisor;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The newest saved states of each supervisor, so a change to its engine settings (for example its
 * rules) can be undone. This is the in-memory history of {@link InMemorySupervisorStore}; a durable
 * store keeps its own.
 */
public final class SupervisorVersions {

  /** Most versions kept per supervisor. */
  public static final int KEPT = 20;

  // each value is an immutable list, replaced whole, so a read needs no lock
  private final Map<String, List<Version>> history = new ConcurrentHashMap<>();

  /**
   * One saved state.
   *
   * @param version the number, counting up from 1
   * @param savedAt when it was saved
   * @param supervisor the supervisor as saved
   */
  public record Version(int version, Instant savedAt, Supervisor supervisor) {}

  /**
   * Remembers a saved supervisor, unless its settings are the newest version's already.
   *
   * @param supervisor the supervisor as saved
   * @param savedAt when it was saved
   * @param keep how many versions to keep
   * @return the number of the newest version
   */
  public int record(final Supervisor supervisor, final Instant savedAt, final int keep) {
    return history
        .compute(
            supervisor.id(),
            (id, versions) -> {
              final List<Version> kept = versions == null ? List.of() : versions;
              final Version newest = kept.isEmpty() ? null : kept.getFirst();
              if (newest != null
                  && newest.supervisor().equals(supervisor.withVersion(newest.version()))) {
                return kept;
              }
              final Deque<Version> next = new ArrayDeque<>(kept);
              final int number = newest == null ? 1 : newest.version() + 1;
              next.addFirst(new Version(number, savedAt, supervisor.withVersion(number)));
              while (next.size() > keep) {
                next.removeLast();
              }
              return List.copyOf(next);
            })
        .getFirst()
        .version();
  }

  /**
   * The saved states of a supervisor.
   *
   * @param id the supervisor id
   * @return newest first; empty for an unknown supervisor
   */
  public List<Version> list(final String id) {
    return history.getOrDefault(id, List.of());
  }

  /**
   * The number of the newest saved state.
   *
   * @param id the supervisor id
   * @return the number; 0 for a supervisor with no saved state
   */
  public int newest(final String id) {
    final List<Version> versions = list(id);
    return versions.isEmpty() ? 0 : versions.getFirst().version();
  }

  /**
   * Forgets a deleted supervisor.
   *
   * @param id the supervisor id
   */
  public void forget(final String id) {
    history.remove(id);
  }
}
