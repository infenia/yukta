// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.docs;

import io.swagger.v3.oas.models.Operation;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;

/**
 * Marks every {@link ApiDeprecated} operation {@code deprecated: true} in the OpenAPI document and
 * says in its description when it goes and what replaces it. Building the document also checks each
 * annotation's dates, so a window shorter than ADR 0014 allows fails the OpenAPI snapshot test.
 */
@Component
public class DeprecatedOperations implements OperationCustomizer {

  @Override
  public Operation customize(final Operation operation, final HandlerMethod handler) {
    final ApiDeprecated deprecated = deprecation(handler);
    if (deprecated == null) {
      return operation;
    }
    final ApiDeprecated.Dates dates = ApiDeprecated.Dates.of(deprecated);
    final String note =
        "Deprecated since "
            + dates.since().toLocalDate()
            + ", removed on or after "
            + dates.sunset().toLocalDate()
            + (deprecated.replacement().isEmpty()
                ? "."
                : "; use " + deprecated.replacement() + ".");
    operation.setDeprecated(true);
    operation.setDescription(
        operation.getDescription() == null ? note : note + " " + operation.getDescription());
    return operation;
  }

  /**
   * The deprecation of a handler, on the method or else on its controller.
   *
   * @param handler the handler the request was mapped to, if any
   * @return its {@link ApiDeprecated}, or null
   */
  public static @Nullable ApiDeprecated deprecation(final @Nullable Object handler) {
    if (!(handler instanceof HandlerMethod method)) {
      return null;
    }
    final ApiDeprecated onMethod = method.getMethodAnnotation(ApiDeprecated.class);
    return onMethod != null
        ? onMethod
        : AnnotationUtils.findAnnotation(method.getBeanType(), ApiDeprecated.class);
  }
}
