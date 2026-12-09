// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.method.tool.utils.McpJsonSchemaGenerator;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The MCP tool list with the input and output schema of each tool ({@code mcp/tools.json}). CI
 * compares it with the base branch and lets only additions through ({@code
 * .github/scripts/contract-compat.py}). Refresh it with {@code yk gradle :mcp:test --tests
 * "*ToolSnapshotTest" -Pyukta.mcp.update=true}.
 */
class ToolSnapshotTest {

  private static final Path SNAPSHOT = Path.of("tools.json");

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(SerializationFeature.INDENT_OUTPUT)
          .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
          .build();

  @Test
  void theToolSchemasAreTheCheckedInSnapshot() throws Exception {
    final Map<String, Object> tools = new TreeMap<>();
    Stream.of(AppMcpTools.class, ConversationTools.class, WorkflowTestTools.class)
        .flatMap(type -> Arrays.stream(type.getMethods()))
        .filter(m -> m.isAnnotationPresent(McpTool.class))
        .forEach(m -> tools.put(name(m), schemas(m)));
    final String actual = JSON.writeValueAsString(tools) + "\n";

    if (Boolean.getBoolean("yukta.mcp.update")) {
      Files.writeString(SNAPSHOT, actual, StandardCharsets.UTF_8);
    }

    assertThat(actual)
        .as("mcp/tools.json is stale; see the Javadoc of ToolSnapshotTest to refresh it")
        .isEqualTo(Files.readString(SNAPSHOT, StandardCharsets.UTF_8));
  }

  private static String name(final Method m) {
    final String name = m.getAnnotation(McpTool.class).name();
    return name.isEmpty() ? m.getName() : name;
  }

  private static Map<String, Object> schemas(final Method m) {
    final Map<String, Object> out = new LinkedHashMap<>();
    out.put("input", JSON.readValue(McpJsonSchemaGenerator.generateForMethodInput(m), Map.class));
    if (m.getAnnotation(McpTool.class).generateOutputSchema()) {
      final Type result =
          ((ParameterizedType) m.getGenericReturnType()).getActualTypeArguments()[0];
      out.put("output", JSON.readValue(McpJsonSchemaGenerator.generateFromType(result), Map.class));
    }
    return out;
  }
}
