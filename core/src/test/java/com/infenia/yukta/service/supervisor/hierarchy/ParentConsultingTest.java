// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.hierarchy;

import com.infenia.yukta.plugin.control.Delegation;
import com.infenia.yukta.plugin.control.VotingMode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** A question to the parents: the mode decides whose answer counts. */
@SuppressWarnings({"PMD.AvoidDuplicateLiterals"})
class ParentConsultingTest {

  private static final List<String> PARENTS = List.of("a", "b", "c");

  private static Delegation how(final VotingMode mode) {
    return new Delegation(mode, Duration.ofMillis(200));
  }

  private static Function<String, Mono<Map<String, Object>>> answers() {
    return parent ->
        switch (parent) {
          case "a" -> Mono.empty();
          case "b" -> Mono.just(Map.of("from", "b"));
          default -> Mono.just(Map.of("from", "c"));
        };
  }

  @Test
  void orderedTakesTheFirstAnswerAndSkipsTheSilent() {
    StepVerifier.create(ParentConsulting.consult(how(VotingMode.ORDERED), PARENTS, answers()))
        .expectNext(Map.of("b", Map.of("from", "b")))
        .verifyComplete();
  }

  @Test
  void allHoldsEveryAnswerGiven() {
    StepVerifier.create(ParentConsulting.consult(how(VotingMode.UNANIMOUS), PARENTS, answers()))
        .expectNext(Map.of("b", Map.of("from", "b"), "c", Map.of("from", "c")))
        .verifyComplete();
  }

  @Test
  void anyTakesAnAnswerAndNeverWaitsForTheSlowOne() {
    final Function<String, Mono<Map<String, Object>>> ask =
        parent -> "a".equals(parent) ? Mono.never() : Mono.just(Map.of("from", parent));
    StepVerifier.create(ParentConsulting.consult(how(VotingMode.FIRST), PARENTS, ask))
        .assertNext(result -> org.assertj.core.api.Assertions.assertThat(result).hasSize(1))
        .verifyComplete();
  }

  @Test
  void slowOrFailingParentIsSilentAndNoAnswerIsEmpty() {
    final Function<String, Mono<Map<String, Object>>> ask =
        parent -> "a".equals(parent) ? Mono.never() : Mono.error(new IllegalStateException("down"));
    for (final VotingMode mode :
        List.of(VotingMode.ORDERED, VotingMode.FIRST, VotingMode.UNANIMOUS)) {
      StepVerifier.create(ParentConsulting.consult(how(mode), PARENTS, ask))
          .expectNext(Map.of())
          .verifyComplete();
    }
  }

  @Test
  void anEmptyAnswerIsNoAnswer() {
    StepVerifier.create(
            ParentConsulting.consult(
                how(VotingMode.ORDERED), PARENTS, parent -> Mono.just(Map.of())))
        .expectNext(Map.of())
        .verifyComplete();
  }
}
