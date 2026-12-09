// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.testing.Fixtures;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** Tests for {@link WorkflowProgress}. */
@SuppressWarnings({"PMD.TooManyMethods", "PMD.AvoidDuplicateLiterals"})
@NoArgsConstructor
class WorkflowProgressTest {

  @Test
  void testWorkflowProgressCreation() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final List<TaskProgress> tasks = List.of();

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.SUCCEEDED, tasks, startTime, endTime);

    assertThat(progress.executionId()).isEqualTo("exec-1");
    assertThat(progress.sessionId()).isEqualTo("session-1");
    assertThat(progress.workflowId()).isEqualTo("workflow-1");
    assertThat(progress.status()).isEqualTo(RunStatus.SUCCEEDED);
    assertThat(progress.startTime()).isEqualTo(startTime);
    assertThat(progress.endTime()).isEqualTo(endTime);
    assertThat(progress.tasks()).isNotNull().isEmpty();
  }

  @Test
  void testWorkflowProgressWithTasks() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final TaskProgress task1 =
        new TaskProgress("node-1", "module-1", RunStatus.SUCCEEDED, startTime, endTime, null);
    final TaskProgress task2 =
        new TaskProgress("node-2", "module-2", RunStatus.RUNNING, startTime, null, null);
    final List<TaskProgress> tasks = List.of(task1, task2);

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.RUNNING, tasks, startTime, endTime);

    assertThat(progress.tasks()).hasSize(2).contains(task1, task2);
  }

  @Test
  void testWorkflowProgressTasksImmutability() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final TaskProgress task1 =
        new TaskProgress("node-1", "module-1", RunStatus.SUCCEEDED, startTime, endTime, null);
    final List<TaskProgress> originalTasks = List.of(task1);

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-1",
            "session-1",
            "workflow-1",
            RunStatus.SUCCEEDED,
            originalTasks,
            startTime,
            endTime);

    assertThat(progress.tasks()).hasSize(1);
    assertThatThrownBy(() -> progress.tasks().add(null))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void testWorkflowProgressWithNullEndTime() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final List<TaskProgress> tasks = List.of();

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.RUNNING, tasks, startTime, null);

    assertThat(progress.status()).isEqualTo(RunStatus.RUNNING);
    assertThat(progress.endTime()).isNull();
    assertThat(progress.startTime()).isNotNull();
  }

  @Test
  void testWorkflowProgressWithNullStartTime() {
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final List<TaskProgress> tasks = List.of();

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-2", "session-2", "workflow-2", RunStatus.PENDING, tasks, null, endTime);

    assertThat(progress.status()).isEqualTo(RunStatus.PENDING);
    assertThat(progress.startTime()).isNull();
    assertThat(progress.endTime()).isNotNull();
  }

  @Test
  void testWorkflowProgressWithBothNullTimes() {
    final List<TaskProgress> tasks = List.of();

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-3", "session-3", "workflow-3", RunStatus.QUEUED, tasks, null, null);

    assertThat(progress.status()).isEqualTo(RunStatus.QUEUED);
    assertThat(progress.startTime()).isNull();
    assertThat(progress.endTime()).isNull();
  }

  @Test
  void testWorkflowProgressStatus() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final List<TaskProgress> tasks = List.of();

    final WorkflowProgress inProgress =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.RUNNING, tasks, startTime, null);
    final WorkflowProgress completed =
        Fixtures.workflowProgress(
            "exec-2", "session-2", "workflow-2", RunStatus.SUCCEEDED, tasks, startTime, endTime);
    final WorkflowProgress failed =
        Fixtures.workflowProgress(
            "exec-3", "session-3", "workflow-3", RunStatus.FAILED, tasks, startTime, endTime);

    assertThat(inProgress.status()).isEqualTo(RunStatus.RUNNING);
    assertThat(completed.status()).isEqualTo(RunStatus.SUCCEEDED);
    assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
  }

  @Test
  void testWorkflowProgressIdentifiers() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final List<TaskProgress> tasks = List.of();

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-xyz",
            "session-abc",
            "workflow-123",
            RunStatus.SUCCEEDED,
            tasks,
            startTime,
            endTime);

    assertThat(progress.executionId()).isEqualTo("exec-xyz");
    assertThat(progress.sessionId()).isEqualTo("session-abc");
    assertThat(progress.workflowId()).isEqualTo("workflow-123");
  }

  @Test
  void testWorkflowProgressWithMultipleTasks() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final Instant time1 = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant time2 = LocalDateTime.of(2026, 5, 30, 10, 1, 0).toInstant(ZoneOffset.UTC);
    final Instant time3 = LocalDateTime.of(2026, 5, 30, 10, 2, 0).toInstant(ZoneOffset.UTC);
    final Instant time4 = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final TaskProgress task1 =
        new TaskProgress("node-1", "module-1", RunStatus.SUCCEEDED, time1, time2, null);
    final TaskProgress task2 =
        new TaskProgress("node-2", "module-2", RunStatus.SUCCEEDED, time2, time3, null);
    final TaskProgress task3 =
        new TaskProgress("node-3", "module-3", RunStatus.SUCCEEDED, time3, time4, null);
    final List<TaskProgress> tasks = List.of(task1, task2, task3);

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.SUCCEEDED, tasks, startTime, endTime);

    assertThat(progress.tasks())
        .hasSize(3)
        .extracting(TaskProgress::nodeId)
        .containsExactly("node-1", "node-2", "node-3");
  }

  @Test
  void testWorkflowProgressEquality() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final List<TaskProgress> tasks = List.of();

    final WorkflowProgress progress1 =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.SUCCEEDED, tasks, startTime, endTime);
    final WorkflowProgress progress2 =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.SUCCEEDED, tasks, startTime, endTime);

    assertThat(progress1).isEqualTo(progress2);
  }

  @Test
  void testWorkflowProgressHashCode() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final List<TaskProgress> tasks = List.of();

    final WorkflowProgress progress1 =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.SUCCEEDED, tasks, startTime, endTime);
    final WorkflowProgress progress2 =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.SUCCEEDED, tasks, startTime, endTime);

    assertThat(progress1.hashCode()).isEqualTo(progress2.hashCode());
  }

  @Test
  void testWorkflowProgressToString() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final List<TaskProgress> tasks = List.of();

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.SUCCEEDED, tasks, startTime, endTime);

    final String toString = progress.toString();
    assertThat(toString).isNotNull().contains("exec-1", "session-1", "workflow-1");
  }

  @Test
  void testWorkflowProgressRecord() {
    final Instant startTime = LocalDateTime.of(2026, 5, 30, 10, 0, 0).toInstant(ZoneOffset.UTC);
    final Instant endTime = LocalDateTime.of(2026, 5, 30, 10, 5, 0).toInstant(ZoneOffset.UTC);
    final TaskProgress task =
        new TaskProgress("node-1", "module-1", RunStatus.SUCCEEDED, startTime, endTime, null);
    final List<TaskProgress> tasks = List.of(task);

    final WorkflowProgress progress =
        Fixtures.workflowProgress(
            "exec-1", "session-1", "workflow-1", RunStatus.SUCCEEDED, tasks, startTime, endTime);

    assertThat(progress)
        .isNotNull()
        .extracting(
            WorkflowProgress::executionId,
            WorkflowProgress::sessionId,
            WorkflowProgress::workflowId,
            WorkflowProgress::status,
            p -> p.tasks().size(),
            WorkflowProgress::startTime,
            WorkflowProgress::endTime)
        .containsExactly(
            "exec-1", "session-1", "workflow-1", RunStatus.SUCCEEDED, 1, startTime, endTime);
  }

  @Test
  void definitionVersion_isNullUnlessGiven() {
    final WorkflowProgress without =
        Fixtures.workflowProgress(
            "e", "s", "w", RunStatus.RUNNING, List.of(), null, null, RunControlState.PAUSED);
    final WorkflowProgress with =
        Fixtures.workflowProgress(
            "e",
            "s",
            "w",
            RunStatus.RUNNING,
            List.of(),
            null,
            null,
            RunControlState.PAUSED,
            "ab12");

    assertThat(without.definitionVersion()).isNull();
    assertThat(without.controlState()).isEqualTo(RunControlState.PAUSED);
    assertThat(with.definitionVersion()).isEqualTo("ab12");
  }
}
