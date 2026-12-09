// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.constraints.Pattern;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A session ID that may be saved: letters, digits, {@code .}, {@code _} and {@code -}, at most 128,
 * starting with a letter or digit, and not a word the REST paths use. Reads keep the wider {@link
 * SessionId}, so a session saved before this rule can still be read, run and deleted.
 */
@SessionId
@Pattern(
    regexp = "^(?!(?:summaries|validate)$)(?!.*\\.\\.)[A-Za-z0-9][A-Za-z0-9._-]{0,127}$",
    message =
        "Session ID must start with a letter or digit, hold only letters, digits, '.', '_' and"
            + " '-' (no '..', at most 128 characters), and not be 'summaries' or 'validate'")
@Target({
  ElementType.FIELD,
  ElementType.PARAMETER,
  ElementType.ANNOTATION_TYPE,
  ElementType.TYPE_USE
})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = {})
@Documented
public @interface SavedSessionId {
  /**
   * Message for validation failure.
   *
   * @return the error message
   */
  String message() default "Invalid session ID";

  /**
   * Groups for validation.
   *
   * @return the groups
   */
  Class<?>[] groups() default {};

  /**
   * Payload for validation.
   *
   * @return the payload
   */
  Class<? extends Payload>[] payload() default {};
}
