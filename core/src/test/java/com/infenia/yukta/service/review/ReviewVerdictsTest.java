// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.plugin.control.ApprovalNeed;
import com.infenia.yukta.plugin.control.ControlRequest;
import com.infenia.yukta.plugin.control.Decision;
import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.plugin.input.TimeoutAction;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Several supervisors that need an approval become one request. */
class ReviewVerdictsTest {

  private static final ControlRequest REQUEST =
      new ControlRequest(new ExecutionControlCommand.PauseWorkflowCommand("e"), "a", "s", "w");

  private static ApprovalNeed merged(final ApprovalNeed one, final ApprovalNeed two) {
    final List<ReviewVerdicts.Vote> votes =
        List.of(
            new ReviewVerdicts.Vote("a", Decision.requireApproval("1", one)),
            new ReviewVerdicts.Vote("b", Decision.requireApproval("2", two)));
    return ((ReviewVerdict.NeedsApproval) ReviewVerdicts.combine(REQUEST, votes, true)).need();
  }

  private static ApprovalNeed need(
      final InputRisk risk, final Duration ttl, final TimeoutAction action, final String decision) {
    return new ApprovalNeed(risk, null, ttl, action, decision);
  }

  @Test
  void theSameTimeoutIsKept() {
    final ApprovalNeed low =
        need(InputRisk.LOW, Duration.ofMinutes(2), TimeoutAction.USE_DEFAULT, "approve");
    assertThat(merged(low, low)).isEqualTo(low);
  }

  @Test
  void anotherTimeoutDefaultOrHigherRiskGivesTheStrictTimeout() {
    final ApprovalNeed approves = need(InputRisk.LOW, null, TimeoutAction.USE_DEFAULT, "approve");
    for (final ApprovalNeed other :
        List.of(
            need(InputRisk.LOW, null, TimeoutAction.FAIL, null),
            need(InputRisk.LOW, null, TimeoutAction.USE_DEFAULT, "reject"))) {
      assertThat(merged(approves, other).onTimeout()).isEqualTo(TimeoutAction.FAIL);
    }
    assertThat(
            merged(
                    need(InputRisk.LOW, null, TimeoutAction.FAIL, null),
                    need(InputRisk.HIGH, null, TimeoutAction.FAIL, null))
                .risk())
        .isEqualTo(InputRisk.HIGH);
  }

  @Test
  void theShortestTimeToLiveWins() {
    final ApprovalNeed minute =
        need(InputRisk.LOW, Duration.ofMinutes(1), TimeoutAction.FAIL, null);
    final ApprovalNeed hour = need(InputRisk.LOW, Duration.ofHours(1), TimeoutAction.FAIL, null);
    final ApprovalNeed none = need(InputRisk.LOW, null, TimeoutAction.FAIL, null);
    assertThat(merged(hour, minute).ttl()).isEqualTo(Duration.ofMinutes(1));
    assertThat(merged(minute, hour).ttl()).isEqualTo(Duration.ofMinutes(1));
    assertThat(merged(minute, none).ttl()).isEqualTo(Duration.ofMinutes(1));
  }
}
