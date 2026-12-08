// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp;

import com.infenia.yukta.service.ErrorCodes;
import com.infenia.yukta.service.review.ControlRejectedException;
import com.infenia.yukta.service.review.ControlledBySupervisorException;
import lombok.experimental.UtilityClass;
import reactor.core.publisher.Mono;

/**
 * Gives the error of a tool call the code the REST API uses for it ({@code NOT_FOUND: ...}), and
 * tells an agent that a supervisor's refusal is a decision and not an error to retry.
 */
@UtilityClass
public class Refusals {

  /**
   * Names the error of a tool call.
   *
   * @param call the call
   * @param <T> what it returns
   * @return the call, with its errors named
   */
  public static <T> Mono<T> named(final Mono<T> call) {
    return call.onErrorMap(Refusals::named);
  }

  private static Throwable named(final Throwable error) {
    final Throwable cause = error.getCause();
    final String own = ErrorCodes.of(error);
    // a provider that words a refusal for agents keeps the refusal as the cause
    final String code =
        ErrorCodes.INVALID_REQUEST.equals(own) && cause != null && ErrorCodes.of(cause) != null
            ? ErrorCodes.of(cause)
            : own;
    return code == null
        ? error
        : new IllegalArgumentException(
            code + owner(error) + ": " + error.getMessage() + advice(error), error);
  }

  private static String owner(final Throwable error) {
    return error instanceof final ControlledBySupervisorException e && e.getSupervisorId() != null
        ? " (supervisor " + e.getSupervisorId() + ")"
        : "";
  }

  private static String advice(final Throwable error) {
    return switch (error) {
      case ControlledBySupervisorException _ ->
          ". This is the decision of the owner, not an error to retry; tell the user.";
      case ControlRejectedException _ ->
          ". A supervisor refused this; do not retry it, tell the user.";
      default -> "";
    };
  }
}
