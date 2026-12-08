// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.log;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

@NoArgsConstructor
@SuppressWarnings("PMD.AvoidDuplicateLiterals")
class InMemoryExecutionLogStoreTest {

  /** Copies an event with the given timestamp. */
  private static final BiFunction<ExecutionLogEvent, Instant, ExecutionLogEvent> WITH_TIME =
      (event, time) ->
          new ExecutionLogEvent(
              event.type(),
              event.executionId(),
              event.sessionId(),
              event.workflowId(),
              event.definitionVersion(),
              event.status(),
              event.nodeStatuses(),
              event.nodeId(),
              event.payload(),
              time,
              event.initiator());

  @Test
  void eventFactories_fillTheRightFields() {
    final ExecutionLogEvent started = ExecutionLogEvent.started("e1", "s1", "w1", "v1");
    final ExecutionLogEvent finished =
        ExecutionLogEvent.finished("e1", "s1", "w1", "SUCCEEDED", Map.of("n1", "SUCCEEDED"));
    final ExecutionLogEvent aborted = ExecutionLogEvent.aborted(started);

    assertThat(started.type()).isEqualTo(ExecutionLogEvent.Type.RUN_STARTED);
    assertThat(started.definitionVersion()).isEqualTo("v1");
    assertThat(finished.status()).isEqualTo("SUCCEEDED");
    assertThat(finished.nodeStatuses()).containsEntry("n1", "SUCCEEDED");
    assertThat(aborted.type()).isEqualTo(ExecutionLogEvent.Type.RUN_ABORTED);
    assertThat(aborted.status()).isEqualTo("ABORTED");
    assertThat(aborted.executionId()).isEqualTo("e1");
    assertThat(
            new ExecutionLogEvent(
                    started.type(),
                    "e",
                    "s",
                    "w",
                    null,
                    null,
                    null,
                    null,
                    null,
                    started.timestamp(),
                    null)
                .nodeStatuses())
        .isEmpty();
  }

  @Test
  void inMemory_appendsAndDropsRunsOnRecovery() {
    final InMemoryExecutionLogStore store = new InMemoryExecutionLogStore();
    final ExecutionLogEvent first = ExecutionLogEvent.started("a", "s", "w", "v");
    final ExecutionLogEvent second = ExecutionLogEvent.started("b", "s", "w", "v");

    store.append(first);
    store.append(second);
    assertThat(store.readAll().collectList().block()).containsExactly(first, second);

    store.applyRecovery(java.util.Set.of("a"), 0, List.of()).block();
    assertThat(store.readAll().collectList().block()).containsExactly(second);
  }

  @Test
  void compactsToTheNewestRuns() {
    final InMemoryExecutionLogStore store = new InMemoryExecutionLogStore(2, 4);
    for (final String run : List.of("r1", "r2", "r3", "r4")) {
      store.append(ExecutionLogEvent.started(run, "s", "w", "v"));
      store.append(ExecutionLogEvent.finished(run, "s", "w", "SUCCEEDED", Map.of()));
    }

    assertThat(store.readAll().collectList().block())
        .extracting(ExecutionLogEvent::executionId)
        .containsOnly("r3", "r4");
  }

  @Test
  void compaction_keepsRunThatIsStillOpen_andDropsEndedOnes() {
    final InMemoryExecutionLogStore store = new InMemoryExecutionLogStore(2, 8);
    store.append(ExecutionLogEvent.started("long", "s", "w", "v"));
    for (final String run : List.of("r2", "r3", "r4")) {
      store.append(ExecutionLogEvent.started(run, "s", "w", "v"));
      store.append(ExecutionLogEvent.finished(run, "s", "w", "SUCCEEDED", Map.of()));
    }
    store.append(ExecutionLogEvent.started("r5", "s", "w", "v"));

    assertThat(store.readAll().collectList().block())
        .extracting(ExecutionLogEvent::executionId)
        .contains("long", "r4", "r5")
        .doesNotContain("r2");
  }

  @Test
  void compaction_treatsAbortedRunsAsEnded_andRanksRunsByTheirLastEvent() {
    final InMemoryExecutionLogStore store = new InMemoryExecutionLogStore(1, 7);
    final ExecutionLogEvent lost = ExecutionLogEvent.started("lost", "s", "w", "v");
    store.append(lost);
    store.append(ExecutionLogEvent.nodeFinished("lost", "s", "w", "n"));
    store.append(ExecutionLogEvent.aborted(lost));
    store.append(ExecutionLogEvent.started("a", "s", "w", "v"));
    store.append(ExecutionLogEvent.finished("a", "s", "w", "SUCCEEDED", Map.of()));
    store.append(ExecutionLogEvent.started("b", "s", "w", "v"));
    store.append(ExecutionLogEvent.finished("b", "s", "w", "SUCCEEDED", Map.of()));

    assertThat(store.readAll().collectList().block())
        .extracting(ExecutionLogEvent::executionId)
        .containsOnly("b");
  }

  @Test
  void doesNotCompactWhileWithinTheRetainedRuns() {
    final InMemoryExecutionLogStore store = new InMemoryExecutionLogStore(5, 2);
    store.append(ExecutionLogEvent.started("r1", "s", "w", "v"));
    store.append(ExecutionLogEvent.started("r2", "s", "w", "v"));

    assertThat(store.readAll().collectList().block())
        .extracting(ExecutionLogEvent::executionId)
        .contains("r1", "r2");
  }

  @Test
  void compaction_keepsRecentSchedulerChangesButNotOldOnes() {
    final InMemoryExecutionLogStore store = new InMemoryExecutionLogStore(2, 9);
    for (int i = 0; i < 3; i++) {
      store.append(
          ExecutionLogEvent.control(
              true, ExecutionLogEvent.SCHEDULER, "SetLimits(" + i + ")", null));
    }
    for (final String run : List.of("r1", "r2", "r3")) {
      store.append(ExecutionLogEvent.started(run, "s", "w", "v"));
      store.append(ExecutionLogEvent.finished(run, "s", "w", "SUCCEEDED", Map.of()));
    }

    assertThat(store.readAll().collectList().block())
        .filteredOn(e -> ExecutionLogEvent.SCHEDULER.equals(e.executionId()))
        .extracting(ExecutionLogEvent::status)
        .containsExactly("SetLimits(1)", "SetLimits(2)");
    assertThat(store.readAll().collectList().block())
        .extracting(ExecutionLogEvent::executionId)
        .doesNotContain("r1");
  }

  @Test
  void otherEventFactories_fillTheirFields() {
    final ExecutionLogEvent started =
        ExecutionLogEvent.started("e", "s", "w", "v", Map.of("k", "v"));

    assertThat(ExecutionLogEvent.idempotencyKey("e", "key").status()).isEqualTo("key");
    final ExecutionLogEvent resumed = ExecutionLogEvent.resumed(started, "e2");
    assertThat(resumed.type()).isEqualTo(ExecutionLogEvent.Type.RUN_RESUMED);
    assertThat(resumed.status()).isEqualTo("e2");
    assertThat(ExecutionLogEvent.aborted(started, Map.of("n", "FAILED")).nodeStatuses())
        .containsEntry("n", "FAILED");
    assertThat(ExecutionLogEvent.control(true, "e", "PAUSE", null).status()).isEqualTo("PAUSE");
    assertThat(ExecutionLogEvent.control(false, "e", "PAUSE", "no").status())
        .isEqualTo("PAUSE: no");
    assertThat(started.payload()).containsEntry("k", "v");
    assertThat(started.withoutPayload().payload()).isNull();
  }

  @Test
  void newest_returnsTheNewestOfTheTypesFirstUpToTheLimit() {
    final var store = new InMemoryExecutionLogStore();
    store.append(ExecutionLogEvent.started("e1", "s1", "w1", "v1"));
    store.append(ExecutionLogEvent.started("e2", "s1", "w1", "v1"));
    store.append(ExecutionLogEvent.finished("e1", "s1", "w1", "SUCCEEDED", Map.of()));
    store.append(ExecutionLogEvent.started("e3", "s1", "w1", "v1"));
    final var started = java.util.Set.of(ExecutionLogEvent.Type.RUN_STARTED);

    assertThat(
            store
                .newest(started, null, 2)
                .map(ExecutionLogEvent::executionId)
                .collectList()
                .block())
        .containsExactly("e3", "e2");
    assertThat(
            store
                .newest(started, "e1", 5)
                .map(ExecutionLogEvent::executionId)
                .collectList()
                .block())
        .containsExactly("e1");
    assertThat(store.newest(started, "none", 5).collectList().block()).isEmpty();
  }

  @Test
  void purgeEndedBefore_goesByTheLastStartOrEnd_andKeepsOpenRunsAndTheScheduler() {
    final InMemoryExecutionLogStore store = new InMemoryExecutionLogStore();
    final Instant old = Instant.parse("2026-01-01T00:00:00Z");
    final Instant recent = Instant.parse("2026-06-01T00:00:00Z");
    final ExecutionLogEvent oldStart = ExecutionLogEvent.started("old", "s", "w", "v");
    store.append(WITH_TIME.apply(oldStart, old.plusSeconds(5)));
    store.append(
        WITH_TIME.apply(ExecutionLogEvent.finished("old", "s", "w", "SUCCEEDED", Map.of()), old));
    store.append(WITH_TIME.apply(ExecutionLogEvent.nodeFinished("old", "s", "w", "n"), recent));
    store.append(WITH_TIME.apply(ExecutionLogEvent.started("late", "s", "w", "v"), old));
    store.append(
        WITH_TIME.apply(
            ExecutionLogEvent.finished("late", "s", "w", "SUCCEEDED", Map.of()), recent));
    store.append(WITH_TIME.apply(ExecutionLogEvent.started("open", "s", "w", "v"), old));
    store.append(WITH_TIME.apply(ExecutionLogEvent.limitsChanged(1, 1), old));

    assertThat(store.purgeEndedBefore(Instant.parse("2026-03-01T00:00:00Z")).block())
        .containsExactly("old");
    assertThat(store.forExecution("old").collectList().block()).isEmpty();
    assertThat(store.readAll().collectList().block())
        .extracting(ExecutionLogEvent::executionId)
        .containsExactly("late", "late", "open", ExecutionLogEvent.SCHEDULER);
    assertThat(store.purgeEndedBefore(Instant.parse("2026-03-01T00:00:00Z")).block()).isEmpty();
  }
}
