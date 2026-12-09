// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.dto.response;

import java.util.List;
import java.util.Map;

/**
 * What a client needs to know before it talks to this server.
 *
 * @param serverVersion the release of the server
 * @param apiVersion the major version of the REST API
 * @param minClientVersion the oldest {@code yukta-cli} release that works with this server
 * @param features the features this server has (core ones, then optional ones)
 * @param contracts for each contract, the major versions this server accepts
 */
public record ServerMeta(
    String serverVersion,
    int apiVersion,
    String minClientVersion,
    List<String> features,
    Map<String, List<Integer>> contracts) {

  /** Copies the lists. */
  public ServerMeta {
    features = List.copyOf(features);
    contracts = Map.copyOf(contracts);
  }
}
