// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

import java.util.LinkedHashMap;
import java.util.Map;
import lombok.experimental.UtilityClass;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * A signal as the supervisor wire sends it ({@code schema/supervisor/v1/signal.schema.json}): the
 * record's fields plus the names a client switches on, which the Java types do not carry: {@code
 * type} on the signal ({@code Event}, {@code Review}, ...), {@code type} on an event ({@code
 * NodeStatusChanged}, ...) and {@code op} on a reviewed command ({@code run.stop}, ...). Every
 * transport (the agent API, the process engine) writes signals through this, so they agree.
 *
 * @since 0.1.0
 */
@UtilityClass
public class SignalJson {

  private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {};
  private static final String TYPE = "type";

  /**
   * The wire form of a signal.
   *
   * @param signal the signal
   * @param json the mapper of the transport, which decides how times are written
   * @return a mutable map; the caller may add envelope fields
   */
  @SuppressWarnings("unchecked")
  public static Map<String, Object> toWire(final Signal signal, final ObjectMapper json) {
    final Map<String, Object> out = json.convertValue(signal, MAP);
    out.put(TYPE, signal.getClass().getSimpleName());
    switch (signal) {
      case Signal.Event event when out.get("event") instanceof Map<?, ?> map ->
          ((Map<String, Object>) map).put(TYPE, event.event().getClass().getSimpleName());
      case Signal.Review review
          when out.get("request") instanceof Map<?, ?> request
              && request.get("command") instanceof Map<?, ?> command ->
          ((Map<String, Object>) command).put("op", review.request().command().op());
      default -> {
        // no nested names to add
      }
    }
    return out;
  }
}
