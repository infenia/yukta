// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.service.review.ControlRejectedException;
import com.infenia.yukta.service.review.ControlledBySupervisorException;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class RefusalsTest {

  @Test
  void supervisorsRefusalNamesTheCodeTheSupervisorAndTheReason() {
    StepVerifier.create(
            Refusals.named(
                Mono.<String>error(
                    new ControlledBySupervisorException("guard", "guard controls this"))))
        .expectErrorSatisfies(error ->
            assertThat(error)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CONTROLLED_BY_SUPERVISOR (supervisor guard)")
                .hasMessageContaining("guard controls this")
                .hasMessageContaining("not an error to retry"))
        .verify();
  }

  @Test
  void refusalWithNoOwnerAndPlainDenialAreNamedToo() {
    StepVerifier.create(
            Refusals.named(Mono.<String>error(new ControlledBySupervisorException(null, "nobody"))))
        .expectErrorSatisfies(
            error -> assertThat(error).hasMessageStartingWith("CONTROLLED_BY_SUPERVISOR: nobody"))
        .verify();
    StepVerifier.create(
            Refusals.named(Mono.<String>error(new ControlRejectedException("not on friday"))))
        .expectErrorSatisfies(
            error -> assertThat(error).hasMessageContaining("CONTROL_REJECTED: not on friday"))
        .verify();
    StepVerifier.create(
            Refusals.named(
                Mono.<String>error(
                    new IllegalArgumentException(
                        "Not allowed", new ControlRejectedException("rule")))))
        .expectErrorSatisfies(
            error -> assertThat(error).hasMessage("CONTROL_REJECTED: Not allowed"))
        .verify();
    for (final Throwable cause : new Throwable[] {null, new IllegalStateException("x")}) {
      StepVerifier.create(
              Refusals.named(Mono.<String>error(new IllegalArgumentException("bad", cause))))
          .expectErrorSatisfies(error -> assertThat(error).hasMessage("INVALID_REQUEST: bad"))
          .verify();
    }
    StepVerifier.create(Refusals.named(Mono.just("fine"))).expectNext("fine").verifyComplete();
    StepVerifier.create(Refusals.named(Mono.<String>error(new IllegalStateException("other"))))
        .expectError(IllegalStateException.class)
        .verify();
  }
}
