// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.TaskStatus;
import com.infenia.yukta.plugin.core.LogLevel;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class EventJournalTest {

  private final ExecutionEventFeed feed = new ExecutionEventFeed();
  private final EventJournal journal = new EventJournal(feed);

  private static ExecutionEvent status(final String run) {
    return new ExecutionEvent.WorkflowStatusChanged(
        run, "s", "w", TaskStatus.RUNNING, Instant.EPOCH);
  }

  @Test
  void keepsTheEventsOfTheFeedWhileItRuns() {
    journal.start();
    feed.publish(status("e1"));
    await().untilAsserted(() -> assertThat(journal.events("e1")).containsExactly(status("e1")));
    journal.stop();
    assertThat(feed.subscriberCount()).isZero();
  }

  @Test
  void leavesOutLogLinesAndEventsOfNoRun() {
    journal.accept(
        new ExecutionEvent.LogLine("e1", "s", "w", "n", "text", LogLevel.INFO, Instant.EPOCH));
    journal.accept(new ExecutionEvent.EventsMissed(1, Instant.EPOCH));
    assertThat(journal.events("e1")).isEmpty();
  }

  @Test
  void forgetsTheRunThatWasQuietTheLongest() {
    for (int i = 0; i < EventJournal.MAX_RUNS; i++) {
      journal.accept(status("e" + i));
    }
    journal.accept(status("e0"));
    journal.accept(status("new"));
    assertThat(journal.events("e0")).hasSize(2);
    assertThat(journal.events("e1")).isEmpty();
  }

  @Test
  void doesNotKeepPartOfLongRun() {
    for (int i = 0; i < EventJournal.MAX_EVENTS; i++) {
      journal.accept(status("e"));
    }
    assertThat(journal.events("e")).hasSize(EventJournal.MAX_EVENTS);
    journal.accept(status("e"));
    journal.accept(status("e"));
    assertThat(journal.events("e")).isEmpty();
  }
}
