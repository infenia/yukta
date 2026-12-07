// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FilterEvaluationExceptionTest {

  @Test
  void messageOnlyConstructorKeepsTheMessageAndHasNoCause() {
    final FilterEvaluationException failure = new FilterEvaluationException("bad filter");

    assertThat(failure).isInstanceOf(WorkflowExecutionException.class);
    assertThat(failure).hasMessage("bad filter");
    assertThat(failure.getCause()).isNull();
  }

  @Test
  void messageAndCauseConstructorKeepsBoth() {
    final IllegalArgumentException cause = new IllegalArgumentException("unknown operator");

    final FilterEvaluationException failure =
        new FilterEvaluationException("cannot evaluate filter", cause);

    assertThat(failure).hasMessage("cannot evaluate filter").hasCause(cause);
  }
}
