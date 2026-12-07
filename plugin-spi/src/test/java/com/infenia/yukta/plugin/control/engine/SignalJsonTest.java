// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.plugin.control.ControlRequest;
import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class SignalJsonTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration TIMEOUT = Duration.ofSeconds(5);
  private static final String TYPE = "type";

  @Test
  void eventNamesItsSignalAndItsEvent() {
    final Map<String, Object> wire =
        SignalJson.toWire(
            new Signal.Event(
                "e1",
                new Cursor("c1"),
                new ExecutionEvent.EventsMissed(2, Instant.parse("2026-11-30T10:00:00Z"))),
            JSON);
    assertThat(wire).containsEntry(TYPE, "Event");
    assertThat(((Map<?, ?>) wire.get("event")).get(TYPE)).isEqualTo("EventsMissed");
  }

  @Test
  void eventWithoutAnEventLeavesItUnnamed() {
    final Map<String, Object> wire =
        SignalJson.toWire(new Signal.Event("e2", new Cursor("c2"), null), JSON);
    assertThat(wire).containsEntry("type", "Event");
    assertThat(wire.get("event")).isNull();
  }

  @Test
  void reviewNamesTheOpOfItsCommand() {
    final Map<String, Object> wire =
        SignalJson.toWire(
            new Signal.Review(
                "r1",
                new ControlRequest(
                    new ExecutionControlCommand.StopNodeCommand("x1", "build", true, "why"),
                    "key:ci",
                    "s1",
                    "w1"),
                TIMEOUT),
            JSON);
    assertThat(wire).containsEntry("type", "Review");
    assertThat(((Map<?, ?>) ((Map<?, ?>) wire.get("request")).get("command")).get("op"))
        .isEqualTo("node.stop");
  }

  @Test
  void reviewWithoutRequestOrCommandHasNoOpToName() {
    final Map<String, Object> noRequest =
        SignalJson.toWire(new Signal.Review("r2", null, TIMEOUT), JSON);
    assertThat(noRequest).containsEntry(TYPE, "Review");
    assertThat(noRequest.get("request")).isNull();

    final Map<String, Object> noCommand =
        SignalJson.toWire(
            new Signal.Review("r3", new ControlRequest(null, "key:ci", null, null, null), TIMEOUT),
            JSON);
    assertThat((Map<?, ?>) ((Map<?, ?>) noCommand.get("request")).get("command")).isNull();
  }

  @Test
  void otherSignalsAreWrittenAsTheyAre() {
    final Map<String, Object> wire =
        SignalJson.toWire(new Signal.Tick(Instant.parse("2026-11-30T10:00:00Z")), JSON);
    assertThat(wire).containsEntry(TYPE, "Tick");
  }
}
