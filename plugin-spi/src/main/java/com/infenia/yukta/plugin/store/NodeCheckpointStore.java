// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.store;

import com.infenia.yukta.message.Message;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Store for the last message produced by each node within an execution.
 *
 * <p>The orchestrator writes a checkpoint after every message a node emits. When a
 * RESTART_FROM_NODE directive is applied, the dispatcher reads the checkpoint of the restart node's
 * direct parents and replays them as synthetic input, bypassing earlier nodes.
 *
 * <p>Implementations must be thread-safe; the default in-memory implementation uses {@link
 * java.util.concurrent.ConcurrentHashMap}.
 *
 * @since 0.1.0
 */
public interface NodeCheckpointStore {

  /**
   * Saves (or overwrites) the last message produced by {@code nodeId} in {@code executionId}.
   *
   * @param executionId the execution identifier
   * @param nodeId the node identifier
   * @param message the message to store
   * @return a Mono that completes when the checkpoint is recorded
   */
  Mono<Void> save(String executionId, String nodeId, Message<?> message);

  /**
   * Saves several messages of a node, in order. Stores that can write a batch in one round trip
   * override it; the default saves them one by one.
   *
   * @param executionId the execution
   * @param nodeId the node
   * @param messages the messages, oldest first
   * @return completes when all are saved
   */
  default Mono<Void> saveAll(
      final String executionId, final String nodeId, final java.util.List<Message<?>> messages) {
    return Flux.fromIterable(messages)
        .concatMap(message -> save(executionId, nodeId, message))
        .then();
  }

  /**
   * Retrieves the last checkpoint for {@code nodeId} in {@code executionId}.
   *
   * @param executionId the execution identifier
   * @param nodeId the node identifier
   * @return a Mono emitting the stored message, or empty if none exists
   */
  Mono<Message<?>> get(String executionId, String nodeId);

  /**
   * Removes all checkpoints for the given execution, releasing memory.
   *
   * <p>Called automatically when an execution finishes (success, error, or stop).
   *
   * <p>Blocking; prefer {@link #clearAsync}, which the orchestrator uses.
   *
   * @param executionId the execution identifier to clear
   */
  void clear(String executionId);

  /**
   * Non-blocking {@link #clear}. The default runs the blocking one on a elastic thread; a store
   * that talks to a database overrides it.
   *
   * @param executionId the execution identifier to clear
   * @return a Mono that completes when the checkpoints are gone
   */
  default Mono<Void> clearAsync(final String executionId) {
    return Mono.<Void>fromRunnable(() -> clear(executionId))
        .subscribeOn(Schedulers.boundedElastic());
  }

  /**
   * Gets every message a node produced in an execution, in the order it produced them.
   *
   * <p>The default only knows the last message; stores that keep the full output override it.
   *
   * @param executionId the execution
   * @param nodeId the node
   * @return the recorded messages, oldest first
   */
  default Flux<Message<?>> getAll(final String executionId, final String nodeId) {
    return get(executionId, nodeId).flux();
  }

  /**
   * Whether {@link #getAll} returns everything the node produced.
   *
   * <p>A store with a size cap reports false once it had to drop messages, so a restart never
   * replays a partial output as if it were complete.
   *
   * @param executionId the execution
   * @param nodeId the node
   *     <p>Blocking; prefer {@link #completeAsync}.
   * @return true if nothing was dropped
   */
  default boolean isComplete(final String executionId, final String nodeId) {
    return true;
  }

  /**
   * Records that a node ended normally and everything it produced has been saved.
   *
   * <p>A durable store makes the output and this marker survive a crash before the returned Mono
   * completes, so {@link #isFinished} can be trusted after a restart. The engine calls it once,
   * when the node's output stream completes (never for a node that failed or was stopped), and
   * waits for it before the completion goes on downstream. A failure here must not fail the run:
   * the node is then simply not reported as finished.
   *
   * @param executionId the execution
   * @param nodeId the node
   * @return a Mono that completes when the marker is durable
   */
  default Mono<Void> markComplete(final String executionId, final String nodeId) {
    return Mono.empty();
  }

  /**
   * Whether the node ended normally and all its output is recorded, as {@link #markComplete} left
   * it. Used to decide which nodes a resume does not run again.
   *
   * @param executionId the execution
   * @param nodeId the node
   *     <p>Blocking; prefer {@link #finishedAsync}.
   * @return true if the node is known to have finished with a complete, durable output
   */
  default boolean isFinished(final String executionId, final String nodeId) {
    return false;
  }

  /**
   * Non-blocking {@link #isComplete}. The default runs the blocking one on an elastic thread.
   *
   * @param executionId the execution
   * @param nodeId the node
   * @return true if nothing was dropped
   */
  default Mono<Boolean> completeAsync(final String executionId, final String nodeId) {
    return Mono.fromCallable(() -> isComplete(executionId, nodeId))
        .subscribeOn(Schedulers.boundedElastic());
  }

  /**
   * Non-blocking {@link #isFinished}. The default runs the blocking one on an elastic thread.
   *
   * @param executionId the execution
   * @param nodeId the node
   * @return true if the node is known to have finished with a complete, durable output
   */
  default Mono<Boolean> finishedAsync(final String executionId, final String nodeId) {
    return Mono.fromCallable(() -> isFinished(executionId, nodeId))
        .subscribeOn(Schedulers.boundedElastic());
  }
}
