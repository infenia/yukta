// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** How a supervisor delegates: the kinds, the modes, the timeout and the defaults. */
@NoArgsConstructor
class DelegationTest {

  @Test
  void delegationNeedsModeAndPositiveTimeout() {
    assertThat(Delegation.DEFAULT.mode()).isEqualTo(VotingMode.ORDERED);
    assertThat(Delegation.DEFAULT.timeout()).isEqualTo(Delegation.DEFAULT_TIMEOUT);
    assertThatThrownBy(() -> new Delegation(VotingMode.UNANIMOUS, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Delegation(VotingMode.QUORUM, Duration.ofSeconds(1)))
        .hasMessageContaining("ORDERED, FIRST or UNANIMOUS");
    assertThatThrownBy(() -> new Delegation(null, Duration.ofSeconds(1)))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new Delegation(VotingMode.FIRST, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new Delegation(VotingMode.FIRST, Duration.ofSeconds(-1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(DelegationKind.values())
        .containsExactly(DelegationKind.APPROVAL, DelegationKind.INPUT, DelegationKind.CONSULT);
  }

  @Test
  void supervisorAsksEachKindTheConfiguredWayElseOrdered() {
    final Delegation all = new Delegation(VotingMode.UNANIMOUS, Duration.ofSeconds(5));
    final Supervisor supervisor =
        new Supervisor(
            "child",
            "t",
            Map.of(),
            false,
            null,
            List.of("a", "b"),
            Map.of(DelegationKind.APPROVAL, all));

    assertThat(supervisor.parents()).containsExactly("a", "b");
    assertThat(supervisor.delegationFor(DelegationKind.APPROVAL)).isEqualTo(all);
    assertThat(supervisor.delegationFor(DelegationKind.INPUT)).isEqualTo(Delegation.DEFAULT);
    assertThat(new Supervisor("x", "t", Map.of(), false, null, null, null).parents()).isEmpty();
    assertThat(new Supervisor("x", "t", Map.of(), false, "d").delegation()).isEmpty();
  }
}
