// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.security;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpMethod;

/**
 * What an API key may do. {@code VIEWER} reads; {@code OPERATOR} also starts, controls and recovers
 * executions; {@code ADMIN} may do everything, including defining sessions and workflows (which can
 * run processes, scripts and SQL) and changing scheduler limits.
 */
public enum ApiRole {
  /** Read-only. */
  VIEWER,
  /** Read, plus start and control executions. */
  OPERATOR,
  /** Everything. */
  ADMIN;

  /** Mutating paths an operator may call. */
  private static final List<String> OPERATOR_PATHS =
      List.of("/api/v1/executions/", "/api/v1/conversations/");

  /** Starting a workflow and stopping its runs: the only session paths an operator may change. */
  private static final Pattern RUNS_PATH =
      Pattern.compile("^/api/v1/sessions/[^/]+/workflows/[^/]+/executions(?:/stop)?$");

  /** What a person does with their own inbox: any role may, nobody else's state is touched. */
  private static final String INBOX_PATH = "/api/v1/notifications/";

  /**
   * The experimental assistant's model relay: it changes nothing in Yukta, and the MCP tools the
   * assistant calls check the key's role themselves.
   */
  private static final String ASSISTANT_PATH = "/api/v1/assistant/";

  /** The effective configuration: paths, hosts and allow-lists, so reading it needs ADMIN. */
  private static final String CONFIG_PATH = "/api/v1/config";

  /**
   * Whether this role may make the request.
   *
   * @param method the HTTP method
   * @param path the request path
   * @return true if allowed
   */
  public boolean allows(final HttpMethod method, final String path) {
    final boolean read =
        (HttpMethod.GET.equals(method)
                || HttpMethod.HEAD.equals(method)
                || HttpMethod.OPTIONS.equals(method))
            && !(CONFIG_PATH.equals(path) || path.startsWith(CONFIG_PATH + "/"));
    // no ".." segments: a prefix match must not be a way out of the prefix
    return this == ADMIN
        || read
        || ((path.startsWith(INBOX_PATH) || path.startsWith(ASSISTANT_PATH))
            && !path.contains(".."))
        || (this == OPERATOR
            && !path.contains("..")
            && (OPERATOR_PATHS.stream().anyMatch(path::startsWith)
                || (HttpMethod.POST.equals(method) && RUNS_PATH.matcher(path).matches())));
  }
}
