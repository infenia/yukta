// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.model.execution.TaskProgress;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.testing.Fixtures;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Tests for {@link ExecutionResponse}. */
class ExecutionResponseTest {

  @Test
  void nodesKeepTheirBreakpoint() {
    final TaskProgress plain =
        new TaskProgress("a", "T", RunStatus.RUNNING, Instant.EPOCH, null, Map.of());
    final TaskProgress held =
        new TaskProgress(
            "b",
            "T",
            RunStatus.RUNNING,
            null,
            null,
            Map.of(),
            new TaskProgress.Breakpoint("f", "v"),
            null);

    final ExecutionResponse response =
        ExecutionResponse.from(
            Fixtures.workflowProgress(
                "e", "s", "w", RunStatus.RUNNING, List.of(plain, held), Instant.EPOCH, null));

    assertThat(response.tasks())
        .extracting(ExecutionResponse.Task::breakpoint)
        .containsExactly(null, new ExecutionResponse.Breakpoint("f", "v"));
  }
}
