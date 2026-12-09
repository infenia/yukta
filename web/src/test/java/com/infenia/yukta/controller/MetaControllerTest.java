// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.dto.response.ServerMeta;
import com.infenia.yukta.edition.Edition;
import com.infenia.yukta.edition.EditionInfo;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.info.BuildProperties;

/** Tests for {@link MetaController}. */
@NoArgsConstructor
class MetaControllerTest {

  private static ServerMeta show(final StaticListableBeanFactory beans) {
    final EditionInfo edition = new EditionInfo(Edition.PLUS, "x", List.of("postgres"), null);
    final var controller =
        new MetaController(edition, beans.getBeanProvider(BuildProperties.class));
    return Objects.requireNonNull(controller.show().block()).data();
  }

  @Test
  void showsTheVersionOfTheBuildAndItsFeatures() {
    final Properties build = new Properties();
    build.setProperty("version", "1.2.3");
    final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    beans.addBean("build", new BuildProperties(build));

    final ServerMeta meta = show(beans);

    assertThat(meta.serverVersion()).isEqualTo("1.2.3");
    assertThat(meta.apiVersion()).isEqualTo(1);
    assertThat(meta.features()).contains("executions.cursor").endsWith("postgres");
    assertThat(meta.contracts())
        .containsEntry("rest", List.of(1))
        .containsKeys("pluginSpi", "pluginWire", "supervisor", "workflow");
  }

  @Test
  void versionIsUnknownWithoutBuildInformation() {
    assertThat(show(new StaticListableBeanFactory()).serverVersion()).isEqualTo("unknown");
  }
}
