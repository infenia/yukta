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
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class SignalJsonTest {

  private static final String TYPE = "type";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2026-11-30T10:00:00Z");

  @Test
  void eventNamesItsSignalAndItsEventType() {
    final Map<String, Object> wire =
        SignalJson.toWire(
            new Signal.Event("e1", "c1", new ExecutionEvent.EventsMissed(3, NOW)), JSON);

    assertThat(wire).containsEntry(TYPE, "Event");
    assertThat(wire.get("event"))
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsEntry(TYPE, "EventsMissed");
  }

  @Test
  void reviewedCommandCarriesItsOpName() {
    final Map<String, Object> wire =
        SignalJson.toWire(
            new Signal.Review(
                "r1",
                new ControlRequest(
                    new ExecutionControlCommand.StopNodeCommand("x1", "build", true, "why"),
                    "key:ci",
                    "s1",
                    "w1"),
                Duration.ofSeconds(5)),
            JSON);

    assertThat(wire).containsEntry(TYPE, "Review");
    assertThat(wire.get("request"))
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .extracting(request -> request.get("command"))
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsEntry("op", "node.stop");
  }

  @Test
  void signalsWithoutNestedEventOrRequestAreWrittenAsTheyAre() {
    final Map<String, Object> noEvent = SignalJson.toWire(new Signal.Event("e1", "c1", null), JSON);
    final Map<String, Object> noRequest =
        SignalJson.toWire(new Signal.Review("r1", null, Duration.ofSeconds(1)), JSON);

    assertThat(noEvent).containsEntry(TYPE, "Event");
    assertThat(noRequest).containsEntry(TYPE, "Review");
    assertThat(SignalJson.toWire(new Signal.Tick(NOW), JSON)).containsEntry(TYPE, "Tick");
  }
}
