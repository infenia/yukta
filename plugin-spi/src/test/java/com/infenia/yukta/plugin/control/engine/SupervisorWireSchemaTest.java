// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.plugin.control.ControlRequest;
import com.infenia.yukta.plugin.control.DelegationKind;
import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.SupervisorContract;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.json.schema.jackson3.DefaultJsonSchemaValidator;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The supervisor wire v1: what the server writes passes {@code signal.schema.json}, the schemas
 * name every op, event and signal the code has, and the contract page's examples are valid.
 */
@NoArgsConstructor
class SupervisorWireSchemaTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
  private static final JsonSchemaValidator VALIDATOR = new DefaultJsonSchemaValidator();
  private static final Pattern JSON_BLOCK = Pattern.compile("```json\\n(.*?)```", Pattern.DOTALL);
  private static final String SIGNAL = "signal";
  private static final String DIRECTIVE = "directive";
  private static final String TYPE = "type";
  private static final String COMMAND = "command";
  private static final String PROPERTIES = "properties";
  private static final String ENUM = "enum";

  @Test
  void everySignalTheServerWrites_isValid() {
    final Instant now = Instant.parse("2026-11-30T10:00:00Z");
    final List<Signal> signals =
        List.of(
            new Signal.Event("e1", new Cursor("c1"), new ExecutionEvent.EventsMissed(3, now)),
            new Signal.Tick(now),
            new Signal.Review(
                "r1",
                new ControlRequest(
                    new ExecutionControlCommand.StopNodeCommand("x1", "build", true, "why"),
                    "key:ci",
                    "s1",
                    "w1"),
                Duration.ofSeconds(5)),
            new Signal.Delegated("d1", DelegationKind.CONSULT, "child", Map.of("q", "?")),
            new Signal.Consulted("k1", DelegationKind.CONSULT, Map.of("p", Map.of("a", 1))),
            new Signal.Started(
                "first", new Cursor("c1"), List.of("x1:RUNNING"), List.of(), List.of()),
            new Signal.Result("k1", Outcome.NOT_OWNED, "not-owned", "x1"));

    for (final Signal signal : signals) {
      final Map<String, Object> wire = SignalJson.toWire(signal, JSON);
      assertThat(refusal(SIGNAL, wire)).as(wire.toString()).isNull();
    }
    final Map<String, Object> review = SignalJson.toWire(signals.get(2), JSON);
    assertThat(review).containsEntry(TYPE, "Review");
    assertThat(((Map<?, ?>) ((Map<?, ?>) review.get("request")).get(COMMAND)).get("op"))
        .isEqualTo("node.stop");
    assertThat(((Map<?, ?>) SignalJson.toWire(signals.get(0), JSON).get("event")).get(TYPE))
        .isEqualTo("EventsMissed");
  }

  @Test
  void schemasNameEveryOpEventAndSignal() {
    final Map<String, Object> signal = schema(SIGNAL);
    final Map<String, Object> directive = schema(DIRECTIVE);
    assertThat(enumAt(signal, "$defs", COMMAND, PROPERTIES, "op", ENUM))
        .containsExactlyInAnyOrderElementsOf(ExecutionControlCommand.OPS.values());
    assertThat(enumAt(directive, "$defs", COMMAND, PROPERTIES, "op", ENUM))
        .containsExactlyInAnyOrderElementsOf(ExecutionControlCommand.OPS.values());
    assertThat(enumAt(signal, "$defs", "event", PROPERTIES, TYPE, ENUM))
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(ExecutionEvent.class.getPermittedSubclasses())
                .map(Class::getSimpleName)
                .toList());
    assertThat(enumAt(signal, PROPERTIES, TYPE, ENUM))
        .containsExactlyElementsOf(SupervisorContract.SIGNAL_KINDS);
  }

  @Test
  void directiveLines_areCheckedBySchema() {
    assertThat(
            refusal(
                DIRECTIVE,
                Map.of(
                    TYPE,
                    COMMAND,
                    "key",
                    "k1",
                    "cause",
                    "tick",
                    COMMAND,
                    Map.of("op", "run.pause", "executionId", "x1"))))
        .isNull();
    assertThat(
            refusal(
                DIRECTIVE,
                Map.of(TYPE, COMMAND, "key", "k1", COMMAND, Map.of("op", "PauseWorkflow"))))
        .isNotNull();
    assertThat(refusal(DIRECTIVE, Map.of(TYPE, "verdict", "answers", "r1", "verdict", "deny")))
        .isNull();
  }

  @Test
  void contractPageExamples_areValid() throws Exception {
    final Path page = findPage();
    if (page == null) {
      return; // built outside the repository checkout
    }
    final String text = Files.readString(page);
    assertThat(examples(section(text, "## Signals", "## Directives")))
        .isNotEmpty()
        .allSatisfy(
            example -> assertThat(refusal(SIGNAL, example)).as(example.toString()).isNull());
    assertThat(examples(section(text, "### Outcomes", "### Selectors")))
        .isNotEmpty()
        .allSatisfy(
            example -> assertThat(refusal("signal", example)).as(example.toString()).isNull());
    assertThat(examples(section(text, "## Directives", "### Causes")))
        .isNotEmpty()
        .allSatisfy(
            example -> assertThat(refusal(DIRECTIVE, example)).as(example.toString()).isNull());
  }

  private static String section(final String text, final String from, final String to) {
    return text.substring(text.indexOf(from), text.indexOf(to));
  }

  private static List<Map<String, Object>> examples(final String section) {
    final Matcher m = JSON_BLOCK.matcher(section);
    final List<Map<String, Object>> out = new java.util.ArrayList<>();
    while (m.find()) {
      final Map<String, Object> doc = JSON.readValue(m.group(1), MAP);
      // a process-engine line carries the signal in an envelope
      out.add(doc.get(SIGNAL) instanceof Map<?, ?> inner ? JSON.convertValue(inner, MAP) : doc);
    }
    return out;
  }

  private static String refusal(final String name, final Object doc) {
    final JsonSchemaValidator.ValidationResponse r =
        VALIDATOR.validate(schema(name), JSON.convertValue(doc, Object.class));
    return r.valid() ? null : r.errorMessage();
  }

  private static Map<String, Object> schema(final String name) {
    final String path = "/schema/supervisor/v1/" + name + ".schema.json";
    try (InputStream in = SupervisorWireSchemaTest.class.getResourceAsStream(path)) {
      return JSON.readValue(Objects.requireNonNull(in, path), MAP);
    } catch (final java.io.IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @SuppressWarnings("unchecked")
  private static List<String> enumAt(final Map<String, Object> schema, final String... path) {
    Object at = schema;
    for (final String key : path) {
      at = ((Map<?, ?>) at).get(key);
    }
    return (List<String>) at;
  }

  private static Path findPage() {
    return Stream.iterate(Path.of("").toAbsolutePath(), Path::getParent)
        .limit(5)
        .filter(p -> p != null)
        .map(p -> p.resolve("docs/reference/supervisors/contract.mdx"))
        .filter(Files::exists)
        .findFirst()
        .orElse(null);
  }
}
