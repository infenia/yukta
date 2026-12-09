// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control.engine;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * A place in an engine's event stream. The value is opaque: compare it, keep it, hand it back. On
 * the wire it is a plain string.
 *
 * @param value the place
 * @since 0.1.0
 */
public record Cursor(@JsonValue String value) {

  /**
   * Creates a cursor.
   *
   * @param value the place
   */
  @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
  public Cursor {}
}
