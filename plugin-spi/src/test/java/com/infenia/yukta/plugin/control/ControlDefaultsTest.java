// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.plugin.control.engine.Directive;
import com.infenia.yukta.plugin.control.engine.EngineContext;
import com.infenia.yukta.plugin.control.engine.EngineReads;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.plugin.input.TimeoutAction;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

/** What the control types fill in when a part is left out. */
class ControlDefaultsTest {

  @Test
  void descriptorWithoutExampleHasAnEmptyOne() {
    assertThat(descriptor(null).exampleSettings()).isEmpty();
    assertThat(descriptor(Map.of("a", 1)).exampleSettings()).containsEntry("a", 1);
  }

  private static SupervisorDescriptor descriptor(final Map<String, Object> example) {
    return new SupervisorDescriptor(
        "n", "d", "u", SupervisorCategory.RULES, Optional.empty(), example);
  }

  @Test
  void nodeEventWithoutMetadataHasNone() {
    assertThat(node(null).metadata()).isEmpty();
    assertThat(node(Map.of("k", "v")).metadata()).containsEntry("k", "v");
  }

  private static ExecutionEvent.NodeStatusChanged node(final Map<String, Object> metadata) {
    return new ExecutionEvent.NodeStatusChanged(
        "e", "s", "w", "n", "m", RunStatus.SUCCEEDED, metadata, Instant.EPOCH);
  }

  @Test
  void missedEventsBelongToNoRun() {
    final ExecutionEvent missed = new ExecutionEvent.EventsMissed(2, Instant.EPOCH);
    assertThat(missed.executionId()).isEmpty();
    assertThat(missed.sessionId()).isIn("", null);
    assertThat(missed.workflowId()).isIn("", null);
  }

  @Test
  void approvalNeedWithoutTimeoutActionFails() {
    assertThat(new ApprovalNeed(InputRisk.LOW, null, null, null, null).onTimeout())
        .isEqualTo(TimeoutAction.FAIL);
  }

  @Test
  void onlyVerdictThatNeedsApprovalCarriesOne() {
    final Directive.ReviewVerdict verdict =
        new Directive.ReviewVerdict(
            "r", Directive.Verdict.REQUIRE_APPROVAL, "why", ApprovalNeed.DEFAULT);
    assertThat(verdict.approval()).isEqualTo(ApprovalNeed.DEFAULT);
  }

  @Test
  void versionIsZeroUntilSaved() {
    final Supervisor unsaved = new Supervisor("a", "t", Map.of(), false);
    assertThat(unsaved.version()).isZero();
    assertThat(unsaved.withVersion(3).version()).isEqualTo(3);
  }

  @Test
  void detachedContextHasNoTicksAndNothingToRead() {
    final EngineContext context = EngineContext.detached("a");
    assertThat(context.self()).isEqualTo("a");
    assertThat(context.reads()).isSameAs(EngineReads.NONE);
    assertThat(context.reviewTimeout()).hasSeconds(5);
    assertThat(context.clock().instant()).isAfter(Instant.EPOCH);
    StepVerifier.create(context.ticks(Duration.ofMillis(1)).take(Duration.ofMillis(20)))
        .verifyComplete();
  }
}
