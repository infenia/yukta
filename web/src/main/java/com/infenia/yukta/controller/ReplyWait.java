// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.dto.response.WorkflowStartResponse;
import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.service.reply.InMemoryReplyRegistry;
import com.infenia.yukta.service.reply.ReplyStarter;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Starts a run and, with {@code ?wait=<seconds>}, holds the call until the run's {@code REPLY}
 * terminal answers: 200 with the reply, or 202 with only the execution id when the wait (capped by
 * {@code yukta.reply.max-wait}) ends first. Without a wait the call answers 202 at once.
 */
@Component
public class ReplyWait {

  /** Starts the run and waits. */
  private final ReplyStarter starter;

  /**
   * Creates the helper.
   *
   * @param replies the open waits
   * @param maxWait {@code yukta.reply.max-wait}, the longest a call may wait (default 30 s)
   */
  public ReplyWait(
      final InMemoryReplyRegistry replies,
      @Value("${yukta.reply.max-wait:30s}") final Duration maxWait) {
    this.starter = new ReplyStarter(replies, maxWait);
  }

  /**
   * Starts the run and answers the call.
   *
   * @param waitSeconds the {@code wait} query parameter, or null
   * @param payload the start payload
   * @param start starts the run with a payload and gives its execution id
   * @param accepted the message of a 202 answer
   * @return 200 with the reply, or 202
   */
  public Mono<ResponseEntity<ApiResponse<WorkflowStartResponse>>> start(
      @Nullable final Integer waitSeconds,
      final Map<String, Object> payload,
      final Function<Map<String, Object>, Mono<String>> start,
      final String accepted) {
    return starter
        .start(waitSeconds, payload, start)
        .map(run ->
            run.replied()
                ? ResponseEntity.ok(
                    ApiResponse.success(
                        200,
                        "Run replied",
                        new WorkflowStartResponse(run.executionId(), run.reply())))
                : ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(
                        ApiResponse.success(
                            202, accepted, new WorkflowStartResponse(run.executionId()))));
  }
}
