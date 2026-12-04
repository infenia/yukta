// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.docs;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/**
 * Marks a REST endpoint (a handler method, or every handler of a controller) as deprecated, the way
 * ADR 0014 D4 asks: the response carries {@code Deprecation} (RFC 9745), {@code Sunset} (RFC 8594)
 * and, with a {@link #replacement()}, {@code Link: <..>; rel="successor-version"}; the OpenAPI
 * operation is {@code deprecated: true}; each call is counted in {@code
 * yukta.api.deprecated{route}}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface ApiDeprecated {

  /** Shortest time between deprecating an endpoint and removing it (ADR 0014 D4). */
  int MIN_WINDOW_MONTHS = 6;

  /**
   * The day it was deprecated.
   *
   * @return an ISO date, such as {@code 2026-12-05}
   */
  String since();

  /**
   * The first day it may be removed, at least {@value #MIN_WINDOW_MONTHS} months after {@link
   * #since()}.
   *
   * @return an ISO date
   */
  String sunset();

  /**
   * What to call instead.
   *
   * @return a path such as {@code /api/v2/executions}, or empty for none
   */
  String replacement() default "";

  /** The dates of an {@link ApiDeprecated}, checked. */
  record Dates(ZonedDateTime since, ZonedDateTime sunset) {

    /**
     * Reads and checks the dates.
     *
     * @param deprecated the annotation
     * @return its dates, at midnight UTC
     * @throws IllegalArgumentException if a date does not parse or the window is too short
     */
    public static Dates of(final ApiDeprecated deprecated) {
      final LocalDate since = LocalDate.parse(deprecated.since());
      final LocalDate sunset = LocalDate.parse(deprecated.sunset());
      if (sunset.isBefore(since.plusMonths(MIN_WINDOW_MONTHS))) {
        throw new IllegalArgumentException(
            "@ApiDeprecated sunset "
                + sunset
                + " is less than "
                + MIN_WINDOW_MONTHS
                + " months after "
                + since);
      }
      return new Dates(since.atStartOfDay(ZoneOffset.UTC), sunset.atStartOfDay(ZoneOffset.UTC));
    }
  }
}
