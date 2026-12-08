// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;

/**
 * An error answer, {@code application/problem+json} (RFC 9457).
 *
 * @param type always {@code about:blank}: the code tells the kind
 * @param title the name of the HTTP status
 * @param status the HTTP status
 * @param detail what went wrong, for a person
 * @param instance the path of the request
 * @param code what went wrong, for a program; a code keeps its meaning
 * @param errors the fields that are wrong, or facts about the refusal
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@Schema(description = "An error answer (RFC 9457 problem details)")
public record Problem(
    @Schema(example = "about:blank") String type,
    @Schema(description = "The name of the HTTP status", example = "Not Found") String title,
    @Schema(description = "The HTTP status", example = "404") int status,
    @Schema(description = "What went wrong, for a person") @Nullable String detail,
    @Schema(description = "The path of the request") String instance,
    @Schema(description = "What went wrong, for a program", example = "NOT_FOUND") String code,
    @Schema(description = "The wrong fields, or facts about the refusal") List<FieldError> errors) {

  /** Compact constructor that copies the errors. */
  public Problem {
    errors = List.copyOf(errors);
  }

  /**
   * A field and what is wrong with it.
   *
   * @param field the field
   * @param message what is wrong
   */
  @Schema(description = "A field and what is wrong with it")
  public record FieldError(
      @Schema(example = "sessionId") String field,
      @Schema(example = "must not be blank") String message) {}

  /**
   * Describes an error.
   *
   * @param status the HTTP status
   * @param code the code, or null for the one of the status
   * @param detail what went wrong
   * @param instance the path of the request
   * @param errors the wrong fields
   * @return the problem
   */
  @SuppressWarnings("PMD.ShortMethodName")
  public static Problem of(
      final HttpStatus status,
      @Nullable final String code,
      @Nullable final String detail,
      final String instance,
      final List<FieldError> errors) {
    return new Problem(
        "about:blank",
        status.getReasonPhrase(),
        status.value(),
        detail,
        instance,
        code == null ? codeOf(status) : code,
        errors);
  }

  /** Spring renames the constants of 413 and 422, and a code has to stay. */
  private static String codeOf(final HttpStatus status) {
    return switch (status.value()) {
      case 400 -> "INVALID_REQUEST";
      case 413 -> "CONTENT_TOO_LARGE";
      case 422 -> "UNPROCESSABLE_CONTENT";
      case 429 -> "RATE_LIMITED";
      case 500 -> "INTERNAL_ERROR";
      default -> status.name();
    };
  }
}
