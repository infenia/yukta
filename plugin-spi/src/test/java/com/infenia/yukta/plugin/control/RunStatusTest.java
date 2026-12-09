// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** Tests for {@link RunStatus}. */
@NoArgsConstructor
@SuppressWarnings("PMD.TooManyMethods")
class RunStatusTest {

  @Test
  void isTerminal_successStatus_returnsTrue() {
    // When
    final boolean actualResult = RunStatus.SUCCEEDED.isTerminal();

    // Then
    assertThat(actualResult).isTrue();
  }

  @Test
  void isTerminal_failureStatus_returnsTrue() {
    // When
    final boolean actualResult = RunStatus.FAILED.isTerminal();

    // Then
    assertThat(actualResult).isTrue();
  }

  @Test
  void isTerminal_stoppedStatus_returnsTrue() {
    assertThat(RunStatus.CANCELLED.isTerminal()).isTrue();
  }

  @Test
  void isTerminal_pendingStatus_returnsFalse() {
    // When
    final boolean actualResult = RunStatus.PENDING.isTerminal();

    // Then
    assertThat(actualResult).isFalse();
  }

  @Test
  void isTerminal_runningStatus_returnsFalse() {
    // When
    final boolean actualResult = RunStatus.RUNNING.isTerminal();

    // Then
    assertThat(actualResult).isFalse();
  }

  @Test
  void valueOf_successStatusString_returnsSuccessConstant() {
    // When
    final RunStatus actualStatus = RunStatus.valueOf("SUCCEEDED");

    // Then
    assertThat(actualStatus).isEqualTo(RunStatus.SUCCEEDED);
  }

  @Test
  void valueOf_failureStatusString_returnsFailureConstant() {
    // When
    final RunStatus actualStatus = RunStatus.valueOf("FAILED");

    // Then
    assertThat(actualStatus).isEqualTo(RunStatus.FAILED);
  }

  @Test
  void valueOf_pendingStatusString_returnsPendingConstant() {
    // When
    final RunStatus actualStatus = RunStatus.valueOf("PENDING");

    // Then
    assertThat(actualStatus).isEqualTo(RunStatus.PENDING);
  }

  @Test
  void valueOf_runningStatusString_returnsRunningConstant() {
    // When
    final RunStatus actualStatus = RunStatus.valueOf("RUNNING");

    // Then
    assertThat(actualStatus).isEqualTo(RunStatus.RUNNING);
  }

  @Test
  void valueOf_invalidStatusString_throwsIllegalArgumentException() {
    // When-Then
    assertThatThrownBy(() -> RunStatus.valueOf("INVALID_STATUS"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void values_called_returnsAllEnumConstants() {
    // When
    final RunStatus[] actualValues = RunStatus.values();

    // Then
    assertThat(actualValues)
        .containsExactly(
            RunStatus.PENDING,
            RunStatus.QUEUED,
            RunStatus.RUNNING,
            RunStatus.SUCCEEDED,
            RunStatus.FAILED,
            RunStatus.CANCELLED,
            RunStatus.TIMED_OUT,
            RunStatus.SKIPPED,
            RunStatus.UPSTREAM_FAILED,
            RunStatus.ABORTED);
  }

  @Test
  void values_called_returnsArrayOfTenElements() {
    // When
    final RunStatus[] actualValues = RunStatus.values();

    // Then
    assertThat(actualValues).hasSize(10);
  }

  @Test
  void isTerminal_newNodeEndStates_returnTrue() {
    assertThat(RunStatus.CANCELLED.isTerminal()).isTrue();
    assertThat(RunStatus.TIMED_OUT.isTerminal()).isTrue();
    assertThat(RunStatus.SKIPPED.isTerminal()).isTrue();
    assertThat(RunStatus.UPSTREAM_FAILED.isTerminal()).isTrue();
    assertThat(RunStatus.ABORTED.isTerminal()).isTrue();
    assertThat(RunStatus.QUEUED.isTerminal()).isFalse();
  }

  @Test
  void isTerminalName_handlesTerminalNonTerminalAndUnknownNames() {
    assertThat(RunStatus.isTerminalName("SUCCEEDED")).isTrue();
    assertThat(RunStatus.isTerminalName("TIMED_OUT")).isTrue();
    assertThat(RunStatus.isTerminalName("RUNNING")).isFalse();
    assertThat(RunStatus.isTerminalName("PENDING")).isFalse();
    assertThat(RunStatus.isTerminalName("NODE_PAUSED")).isFalse();
    assertThat(RunStatus.isTerminalName(null)).isFalse();
  }

  @Test
  void named_takesAnyCaseAndListsTheNamesForAnUnknownOne() {
    assertThat(RunStatus.named(" succeeded ")).isEqualTo(RunStatus.SUCCEEDED);
    assertThatThrownBy(() -> RunStatus.named("SUCCESS"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("Unknown status 'SUCCESS'; use one of [PENDING, ");
  }

  @Test
  void renamed_givesThePresentNameOfStoredStatus() {
    assertThat(RunStatus.renamed("SUCCESS")).isEqualTo("SUCCEEDED");
    assertThat(RunStatus.renamed("FAILURE")).isEqualTo("FAILED");
    assertThat(RunStatus.renamed("STOPPED")).isEqualTo("CANCELLED");
    assertThat(RunStatus.renamed("OPEN")).isEqualTo("OPEN");
    assertThat(RunStatus.renamed(null)).isNull();
  }
}
