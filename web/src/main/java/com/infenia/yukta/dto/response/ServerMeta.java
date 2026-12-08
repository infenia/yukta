// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import java.util.List;

/**
 * What a client needs to know before it talks to this server.
 *
 * @param serverVersion the release of the server
 * @param apiVersion the major version of the REST API
 * @param minClientVersion the oldest {@code yukta-cli} release that works with this server
 * @param features the optional features this server has
 */
public record ServerMeta(
    String serverVersion, int apiVersion, String minClientVersion, List<String> features) {

  /** Copies the feature list. */
  public ServerMeta {
    features = List.copyOf(features);
  }
}
