// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** A plugin failure with a stable code and a verdict on retrying. */
@NoArgsConstructor
class PluginExceptionTest {

  @Test
  void carriesItsCodeAndWhetherToRetry() {
    final PluginException fatal = PluginException.fatal("BAD_PRICE", "negative");
    assertThat(fatal.code()).isEqualTo("BAD_PRICE");
    assertThat(fatal.retryable()).isFalse();
    assertThat(fatal).hasMessage("negative").hasNoCause();

    final IOException cause = new IOException("503");
    final PluginException busy = PluginException.retryable("UPSTREAM_BUSY", "busy", cause);
    assertThat(busy.retryable()).isTrue();
    assertThat(busy).hasCause(cause).isInstanceOf(WorkflowExecutionException.class);
  }

  @Test
  void theCodeIsUpperSnakeCase() {
    assertThatThrownBy(
            () -> {
              throw PluginException.fatal("badPrice", "x");
            })
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("upper snake case");
    assertThatThrownBy(
            () -> {
              throw PluginException.fatal(null, "x");
            })
        .isInstanceOf(NullPointerException.class);
  }
}
