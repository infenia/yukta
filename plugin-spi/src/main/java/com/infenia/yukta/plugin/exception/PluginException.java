// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.exception;

import java.io.Serial;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A plugin failure that says what went wrong and whether another attempt can help. The {@link
 * #code()} is part of the plugin's contract: a workflow's {@code engine.retry.retryOn} and {@code
 * noRetryOn} may name it, so keep it stable when the plugin's classes change. With neither list,
 * {@link #retryable()} decides whether the node's retry policy tries again.
 *
 * <pre>{@code
 * throw PluginException.fatal("INVALID_PRICE", "price must not be negative");
 * throw PluginException.retryable("UPSTREAM_BUSY", "the API answered 503", cause);
 * }</pre>
 *
 * @since 0.1.0
 */
public final class PluginException extends WorkflowExecutionException {

  @Serial private static final long serialVersionUID = 1L;

  /** Upper snake case, as in {@code INVALID_PRICE}: never confused with a class name. */
  private static final Pattern CODE_SHAPE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

  /** The stable name of the failure. */
  private final String errorCode;

  /** Whether another attempt can help. */
  private final boolean canRetry;

  /**
   * Creates the failure. The code is already checked by the caller, so the constructor never
   * throws.
   *
   * @param code its stable name, upper snake case ({@code INVALID_PRICE})
   * @param message what went wrong
   * @param retryable whether another attempt can help
   * @param cause what caused it, or {@code null}
   */
  private PluginException(
      final String code, final String message, final boolean retryable, final Throwable cause) {
    super(message, cause);
    this.errorCode = code;
    this.canRetry = retryable;
  }

  /**
   * Validates the code before any object is constructed.
   *
   * @param code the code to check
   * @return the code
   * @throws IllegalArgumentException if the code is not upper snake case
   */
  private static String checkedCode(final String code) {
    if (!CODE_SHAPE.matcher(Objects.requireNonNull(code, "code")).matches()) {
      throw new IllegalArgumentException(
          "A plugin error code is upper snake case, 1 to 64 characters: '" + code + "'");
    }
    return code;
  }

  /**
   * A failure another attempt cannot fix, such as bad input.
   *
   * @param code its stable name
   * @param message what went wrong
   * @return the failure
   */
  public static PluginException fatal(final String code, final String message) {
    return new PluginException(checkedCode(code), message, false, null);
  }

  /**
   * A failure another attempt may fix, such as a busy upstream.
   *
   * @param code its stable name
   * @param message what went wrong
   * @param cause what caused it, or {@code null}
   * @return the failure
   */
  public static PluginException retryable(
      final String code, final String message, final Throwable cause) {
    return new PluginException(checkedCode(code), message, true, cause);
  }

  /**
   * Whether another attempt can help; used when the node lists neither {@code retryOn} nor {@code
   * noRetryOn}.
   *
   * @return true when worth retrying
   */
  public boolean retryable() {
    return canRetry;
  }

  /**
   * The stable name of the failure, which {@code retryOn} and {@code noRetryOn} may list.
   *
   * @return the code
   */
  public String code() {
    return errorCode;
  }
}
