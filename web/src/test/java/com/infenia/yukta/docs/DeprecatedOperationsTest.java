// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.docs;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.Operation;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

class DeprecatedOperationsTest {

  private final DeprecatedOperations customizer = new DeprecatedOperations();

  /* default */ static class Endpoints {
    @ApiDeprecated(since = "2026-12-05", sunset = "2027-06-05", replacement = "/api/v2/x")
    /* default */ void old() {
      // handler stub
    }

    @ApiDeprecated(since = "2026-12-05", sunset = "2027-06-05")
    /* default */ void gone() {
      // handler stub
    }

    /* default */ void current() {
      // handler stub
    }
  }

  private static HandlerMethod handler(final String name) throws NoSuchMethodException {
    return new HandlerMethod(new Endpoints(), Endpoints.class.getDeclaredMethod(name));
  }

  @Test
  void deprecatedOperation_isMarked_andSaysWhenItGoesAndWhatReplacesIt() throws Exception {
    final Operation operation =
        customizer.customize(new Operation().description("Reads x."), handler("old"));

    assertThat(operation.getDeprecated()).isTrue();
    assertThat(operation.getDescription())
        .isEqualTo(
            "Deprecated since 2026-12-05, removed on or after 2027-06-05; use /api/v2/x. Reads x.");
  }

  @Test
  void deprecatedOperationWithoutDescriptionOrReplacement_getsTheNoteAlone() throws Exception {
    final Operation operation = customizer.customize(new Operation(), handler("gone"));

    assertThat(operation.getDescription())
        .isEqualTo("Deprecated since 2026-12-05, removed on or after 2027-06-05.");
  }

  @Test
  void currentOperation_isLeftAsItIs() throws Exception {
    final Operation operation = customizer.customize(new Operation(), handler("current"));

    assertThat(operation.getDeprecated()).isNull();
    assertThat(operation.getDescription()).isNull();
  }
}
