// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.infenia.yukta.message.Message;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@SuppressWarnings({
  "PMD.CommentDefaultAccessModifier",
  "PMD.LinguisticNaming",
  "PMD.UnitTestAssertionsShouldIncludeMessage"
})
class NodeCheckpointStoreTest {

  /** A store that only knows the last message, as stores written before getAll existed do. */
  private static final class LastOnlyStore implements NodeCheckpointStore {
    private final Message<?> last;

    LastOnlyStore(final Message<?> last) {
      this.last = last;
    }

    @Override
    public Mono<Void> save(
        final String executionId, final String nodeId, final Message<?> message) {
      return Mono.empty();
    }

    @Override
    public Mono<Message<?>> get(final String executionId, final String nodeId) {
      return last == null ? Mono.empty() : Mono.just(last);
    }

    @Override
    public void clear(final String executionId) {
      // nothing recorded
    }
  }

  @Test
  void getAll_defaultsToTheLastMessage() {
    final Message<?> last = mock(com.infenia.yukta.message.DefaultMessage.class);

    StepVerifier.create(new LastOnlyStore(last).getAll("e", "n")).expectNext(last).verifyComplete();
  }

  @Test
  void getAll_defaultIsEmptyWhenNothingIsRecorded() {
    StepVerifier.create(new LastOnlyStore(null).getAll("e", "n")).verifyComplete();
  }

  @Test
  void isComplete_defaultsToTrue() {
    assertTrue(new LastOnlyStore(null).isComplete("e", "n"));
  }

  @Test
  void clearAsync_defaultRunsTheBlockingClear() {
    StepVerifier.create(new LastOnlyStore(null).clearAsync("e")).verifyComplete();
  }

  @Test
  void completeAsync_defaultsToTheBlockingAnswer() {
    StepVerifier.create(new LastOnlyStore(null).completeAsync("e", "n"))
        .expectNext(true)
        .verifyComplete();
  }

  @Test
  void finishedAsync_defaultsToTheBlockingAnswer() {
    StepVerifier.create(new LastOnlyStore(null).finishedAsync("e", "n"))
        .expectNext(false)
        .verifyComplete();
  }

  @Test
  void markComplete_defaultsToDoingNothing_andNothingIsFinished() {
    final LastOnlyStore store = new LastOnlyStore(null);

    StepVerifier.create(store.markComplete("e", "n")).verifyComplete();

    org.junit.jupiter.api.Assertions.assertFalse(store.isFinished("e", "n"));
  }

  @Test
  void saveAll_defaultsToSavingEachMessageInOrder() {
    final List<Message<?>> saved = new ArrayList<>();
    final NodeCheckpointStore store =
        new NodeCheckpointStore() {
          @Override
          public Mono<Void> save(
              final String executionId, final String nodeId, final Message<?> message) {
            return Mono.fromRunnable(() -> saved.add(message));
          }

          @Override
          public Mono<Message<?>> get(final String executionId, final String nodeId) {
            return Mono.empty();
          }

          @Override
          public void clear(final String executionId) {
            // nothing recorded
          }
        };
    final Message<?> first = mock(com.infenia.yukta.message.DefaultMessage.class);
    final Message<?> second = mock(com.infenia.yukta.message.DefaultMessage.class);

    StepVerifier.create(store.saveAll("e", "n", List.of(first, second))).verifyComplete();

    assertEquals(List.of(first, second), saved);
  }
}
