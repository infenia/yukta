// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

/** Tests the code an error gets from its status: a client relies on it. */
class ProblemTest {

  @ParameterizedTest
  @CsvSource({
    "400, INVALID_REQUEST",
    "401, UNAUTHORIZED",
    "403, FORBIDDEN",
    "404, NOT_FOUND",
    "405, METHOD_NOT_ALLOWED",
    "413, CONTENT_TOO_LARGE",
    "422, UNPROCESSABLE_CONTENT",
    "429, RATE_LIMITED",
    "500, INTERNAL_ERROR",
    "503, SERVICE_UNAVAILABLE"
  })
  void statusGivesTheCode(final int status, final String code) {
    final Problem problem = Problem.of(HttpStatus.valueOf(status), null, "d", "/p", List.of());

    assertThat(problem.code()).isEqualTo(code);
    assertThat(problem.status()).isEqualTo(status);
  }
}
