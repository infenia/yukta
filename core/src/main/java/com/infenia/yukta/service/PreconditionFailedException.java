// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service;

/** The resource changed since the caller read it, so a write with {@code If-Match} is refused. */
public class PreconditionFailedException extends IllegalStateException {

  private static final long serialVersionUID = 1L;

  /** Creates the exception. */
  public PreconditionFailedException() {
    super("It changed since you read it (If-Match). Read it again and repeat your change");
  }
}
