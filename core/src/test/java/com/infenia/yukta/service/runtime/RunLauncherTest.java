// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

class RunLauncherTest {

  private static final String BUILD_FAILURE = "cannot build";

  private final RunLauncher launcher = new RunLauncher();

  @Test
  void launch_runThatBuildsWithoutFailing_isLiveUntilItIsCancelled() {
    launcher.launch("e1", Mono::never, null);

    assertThat(launcher.isLive("e1")).isTrue();

    launcher.cancelAll();

    assertThat(launcher.isLive("e1")).isFalse();
  }

  @Test
  void launch_runThatEndsAtOnce_isNotLive() {
    launcher.launch("e1", Mono::empty, null);

    assertThat(launcher.isLive("e1")).isFalse();
  }

  @Test
  void launch_runThatFailsToBuild_givesBackItsSlotAndRethrows() {
    final Runnable leave = mock(Runnable.class);
    final ExecutionScheduler.Admission admission =
        new ExecutionScheduler.Admission(false, Mono.empty(), false, leave);

    assertThatThrownBy(() ->
            launcher.launch(
                "e1",
                () -> {
                  throw new IllegalStateException(BUILD_FAILURE);
                },
                admission))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(BUILD_FAILURE);

    verify(leave).run();
    assertThat(launcher.isLive("e1")).isFalse();
  }

  @Test
  void launch_runThatFailsToBuildWithoutAnAdmission_rethrowsAndRegistersNothing() {
    assertThatThrownBy(() ->
            launcher.launch(
                "e1",
                () -> {
                  throw new IllegalStateException("cannot build");
                },
                null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("cannot build");

    assertThat(launcher.isLive("e1")).isFalse();
  }
}
