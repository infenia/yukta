// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** The methods {@code docs/reference/expressions.mdx} allows are the ones the resolver allows. */
@NoArgsConstructor
class SafeMethodDocsTest {

  @Test
  void theDocumentedMethodsAreTheAllowedOnes() throws IOException {
    final Path docs =
        Stream.iterate(Path.of("").toAbsolutePath(), p -> p != null, Path::getParent)
            .map(p -> p.resolve("docs/reference/expressions.mdx"))
            .filter(Files::exists)
            .findFirst()
            .orElseThrow();
    final String text = Files.readString(docs);
    final int start = text.indexOf("On any receiver:");
    final String list = text.substring(start, text.indexOf("Every method of", start));

    assertThat(Pattern.compile("`(\\w+)`").matcher(list).results().map(m -> m.group(1)))
        .containsExactlyInAnyOrderElementsOf(SafeMethodResolver.ALLOWED);
  }
}
