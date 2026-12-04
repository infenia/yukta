// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.workflow;

import java.io.Serial;

/** A definition written in a format version this server does not read (ADR 0014). */
public final class UnsupportedSchemaVersionException extends IllegalArgumentException {

  /** The error code clients see. */
  public static final String CODE = "UNSUPPORTED_SCHEMA_VERSION";

  @Serial private static final long serialVersionUID = 1L;

  /**
   * Creates the refusal.
   *
   * @param kind what was read, such as {@code workflow definition}
   * @param version the version it declared
   * @param supported the version this server reads
   */
  public UnsupportedSchemaVersionException(
      final String kind, final int version, final int supported) {
    super(
        "Unsupported "
            + kind
            + " schemaVersion "
            + version
            + ": this server reads "
            + supported
            + "; upgrade the server or export the definition again from it");
  }
}
