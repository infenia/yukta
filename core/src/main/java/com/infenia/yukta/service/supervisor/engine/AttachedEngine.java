// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor.engine;

import com.infenia.yukta.plugin.control.engine.SupervisorEngine;

/** An engine of the server itself that needs the id of the attachment it runs under. */
public interface AttachedEngine extends SupervisorEngine {

  /**
   * Tells the engine its attachment; called before it starts.
   *
   * @param attachmentId the attachment id
   */
  void bindTo(String attachmentId);
}
