// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.validation;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Tests for {@link SavedSessionId}. */
class SavedSessionIdTest {

  private record Holder(@SavedSessionId String id) {}

  @ParameterizedTest
  @CsvSource({
    "a, true",
    "Nightly_build-1.2, true",
    "summaries-2, true",
    "summaries, false",
    "validate, false",
    "-a, false",
    ".a, false",
    "a b, false",
    "a..b, false",
    "a:b, false",
    "é, false",
    "'', false"
  })
  void onlyPlainIdsMayBeSaved(final String id, final boolean valid) {
    try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
      assertThat(factory.getValidator().validate(new Holder(id)).isEmpty()).isEqualTo(valid);
      assertThat(factory.getValidator().validate(new Holder("a".repeat(129)))).isNotEmpty();
    }
  }
}
