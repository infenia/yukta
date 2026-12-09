// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The source rules of the frozen SPI (plan E7) that japicmp cannot see. */
class SpiConventionsTest {

  private static final Pattern DEPRECATED =
      Pattern.compile("@Deprecated\\b(?!\\(since = \"[^\"]+\", forRemoval = true\\))");

  private static List<Path> sources() throws IOException {
    // messaging is part of the SPI: plugins see its Message
    try (Stream<Path> files =
        Stream.concat(
            Files.walk(Path.of("src/main/java")),
            Files.walk(Path.of("../messaging/src/main/java")))) {
      return files
          .filter(p -> p.toString().endsWith(".java"))
          .filter(p -> !p.endsWith("package-info.java"))
          .toList();
    }
  }

  @Test
  void everyTypeNamesTheReleaseItCameIn() throws IOException {
    assertThat(sources())
        .isNotEmpty()
        .allSatisfy(p -> assertThat(Files.readString(p)).as(p.toString()).contains("@since "));
  }

  @Test
  void deprecationsNameTheirReleaseAndAreForRemoval() throws IOException {
    assertThat(sources())
        .allSatisfy(p ->
            assertThat(DEPRECATED.matcher(Files.readString(p)).find()).as(p.toString()).isFalse());
  }
}
