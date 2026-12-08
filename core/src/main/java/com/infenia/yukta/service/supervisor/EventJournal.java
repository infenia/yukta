// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor;

import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.Disposables;

/**
 * The events of the newest runs as supervisors got them, so a replay feeds an engine the same
 * modules, metadata, input requests and command outcomes. Log lines are not kept.
 */
// ponytail: in memory and bounded; a run from before a restart is rebuilt from the execution log
// (ReplayEvents). Store the events if replays of old runs need more than statuses.
@Component
@RequiredArgsConstructor
@SuppressWarnings("PMD.UseConcurrentHashMap") // ordered by use, under the lock
public class EventJournal {

  /** Most runs kept; the run that has been quiet the longest goes first. */
  /* default */ static final int MAX_RUNS = 100;

  /** Most events kept per run. A run with more is not kept at all: a part would mislead. */
  /* default */ static final int MAX_EVENTS = 1000;

  private final ExecutionEventFeed feed;
  private final ReentrantLock lock = new ReentrantLock();
  private final Map<String, List<ExecutionEvent>> byRun = new LinkedHashMap<>(16, 0.75f, true);
  private final Disposable.Swap subscription = Disposables.swap();

  /** Starts following the feed. */
  @PostConstruct
  /* default */ void start() {
    subscription.update(feed.events().subscribe(this::accept));
  }

  /** Stops following the feed. */
  @PreDestroy
  /* default */ void stop() {
    subscription.dispose();
  }

  /**
   * The events of a run.
   *
   * @param executionId the run
   * @return its events in order; empty when the run is not kept
   */
  public List<ExecutionEvent> events(final String executionId) {
    lock.lock();
    try {
      final List<ExecutionEvent> events = byRun.getOrDefault(executionId, List.of());
      return events.size() > MAX_EVENTS ? List.of() : List.copyOf(events);
    } finally {
      lock.unlock();
    }
  }

  /* default */ void accept(final ExecutionEvent event) {
    if (event instanceof ExecutionEvent.LogLine || event instanceof ExecutionEvent.EventsMissed) {
      return;
    }
    lock.lock();
    try {
      final List<ExecutionEvent> events =
          byRun.computeIfAbsent(event.executionId(), _ -> new ArrayList<>());
      if (events.size() <= MAX_EVENTS) {
        events.add(event);
      }
      if (byRun.size() > MAX_RUNS) {
        byRun.remove(byRun.keySet().iterator().next());
      }
    } finally {
      lock.unlock();
    }
  }
}
