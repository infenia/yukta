// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.plugin.input.InputOption;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.plugin.input.TimeoutAction;
import java.time.Duration;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@NoArgsConstructor
class ApprovalNeedTest {

  @ParameterizedTest
  @EnumSource(
      value = InputRisk.class,
      names = {"MEDIUM", "HIGH"})
  void timeoutNeverApprovesMoreThanLowRisk(final InputRisk risk) {
    assertThatThrownBy(() ->
            new ApprovalNeed(risk, null, null, TimeoutAction.USE_DEFAULT, InputOption.APPROVE))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("LOW");
    assertThat(
            new ApprovalNeed(risk, null, null, TimeoutAction.USE_DEFAULT, InputOption.REJECT)
                .defaultDecision())
        .isEqualTo(InputOption.REJECT);
  }

  @Test
  void defaultDecisionFitsTheTimeoutAction() {
    assertThatThrownBy(
            () -> new ApprovalNeed(InputRisk.LOW, null, null, TimeoutAction.USE_DEFAULT, null))
        .hasMessageContaining("approve or reject");
    assertThatThrownBy(() ->
            new ApprovalNeed(InputRisk.LOW, null, null, TimeoutAction.FAIL, InputOption.REJECT))
        .hasMessageContaining("USE_DEFAULT");
  }

  @Test
  void readsTheWireForm() {
    assertThat(ApprovalNeed.fromWire(null)).isNull();
    assertThat(ApprovalNeed.fromWire(Map.of())).isEqualTo(ApprovalNeed.DEFAULT);
    assertThat(
            ApprovalNeed.fromWire(
                Map.of(
                    "risk",
                    "low",
                    "route",
                    "ops",
                    "ttlSeconds",
                    60,
                    "onTimeout",
                    "use_default",
                    "defaultDecision",
                    "approve")))
        .isEqualTo(
            new ApprovalNeed(
                InputRisk.LOW,
                "ops",
                Duration.ofMinutes(1),
                TimeoutAction.USE_DEFAULT,
                InputOption.APPROVE));
    assertThatThrownBy(() -> ApprovalNeed.fromWire(Map.of("ttlSeconds", "soon")))
        .hasMessageContaining("number");
    assertThatThrownBy(() -> ApprovalNeed.fromWire(Map.of("route", 1)))
        .hasMessageContaining("text");
  }
}
