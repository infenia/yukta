// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;

class DirectiveSupervisorTest {

  @Test
  void superviseSendsTheCommandOfEachDirectiveInOrder() {
    final ExecutionControlCommand pause = new ExecutionControlCommand.PauseWorkflowCommand("e1");
    final ExecutionControlCommand drain = new ExecutionControlCommand.DrainCommand(true);
    final DirectiveSupervisor supervisor =
        mock(DirectiveSupervisor.class, Mockito.CALLS_REAL_METHODS);
    when(supervisor.directives(ArgumentMatchers.any()))
        .thenReturn(
            Flux.just(
                new Directive.Command("k1", pause, new Cause(Cause.Kind.EVENT, "ev1"), null, null),
                new Directive.Command(
                    "k2", drain, new Cause(Cause.Kind.EVENT, "ev2"), "backlog", null)));

    assertThat(supervisor.supervise(Flux.empty()).collectList().block())
        .containsExactly(pause, drain);
  }
}
