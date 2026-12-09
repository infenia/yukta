// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.e2e.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.e2e.support.Api;
import com.infenia.yukta.e2e.support.E2eTest;
import com.infenia.yukta.e2e.support.Scenarios;
import com.infenia.yukta.e2e.support.Workflows;
import com.infenia.yukta.security.ApiRole;
import java.util.Objects;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Unknown fields, {@code If-Match}, saving one workflow and {@code Idempotency-Key}. */
@E2eTest
@NoArgsConstructor
@SuppressWarnings("PMD.AvoidDuplicateLiterals")
class RequestRulesE2eTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  private final Api api = Api.forRole(ApiRole.ADMIN);

  private EntityExchangeResult<String> send(
      final HttpMethod method,
      final String uri,
      final String header,
      final String value,
      final Object body) {
    return api.client()
        .method(method)
        .uri(uri)
        .header(header, value)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body.toString())
        .exchange()
        .expectBody(String.class)
        .returnResult();
  }

  private String etag(final String uri) {
    return Objects.requireNonNull(
        api.client()
            .get()
            .uri(uri)
            .exchange()
            .expectStatus()
            .isOk()
            .returnResult(String.class)
            .getResponseHeaders()
            .getETag());
  }

  @Test
  void envelopeIgnoresUnknownFieldsAndDefinitionRefusesThem(final Scenarios scenarios) {
    final String id = Scenarios.unique("rules");
    scenarios.track(id);
    final ObjectNode session = (ObjectNode) JSON.readTree(Workflows.echo(id, "x"));
    session.put("addedLater", true);
    assertThat(api.call("POST", "/api/v1/sessions", session.toString()).status()).isEqualTo(200);

    ((ObjectNode) session.path("workflows").path(0).path("edges").path(0)).put("sourceport", "x");
    assertThat(api.call("POST", "/api/v1/sessions", session.toString()).status()).isEqualTo(400);
  }

  @Test
  void writeWithAnOldTagIsRefused(final Scenarios scenarios) {
    final String id = Scenarios.unique("etag");
    final String json = Workflows.echo(id, "x");
    scenarios.track(id);
    assertThat(api.call("POST", "/api/v1/sessions", json).status()).isEqualTo(200);
    final String config = etag("/api/v1/sessions/" + id + "/config");
    final String uri = "/api/v1/sessions/" + id + "/workflows/w";
    final String tag = etag(uri);
    final JsonNode workflow = JSON.readTree(json).path("workflows").path(0);
    final ObjectNode changed = ((ObjectNode) workflow.deepCopy()).put("description", "changed");

    assertThat(send(HttpMethod.PUT, uri, "If-Match", tag, changed).getStatus().value())
        .isEqualTo(200);
    assertThat(send(HttpMethod.PUT, uri, "If-Match", tag, workflow).getStatus().value())
        .isEqualTo(412);
    assertThat(
            send(HttpMethod.POST, "/api/v1/sessions", "If-Match", config, json).getStatus().value())
        .isEqualTo(412);
    assertThat(api.call("GET", uri, null).body()).contains("changed");
    assertThat(etag(uri)).isEqualTo(etag(uri)).isNotEqualTo(tag);
  }

  @Test
  void repeatedPostGetsTheFirstAnswer() {
    final String id = Scenarios.unique("idem");
    final String body = "{\"id\":\"" + id + "\",\"type\":\"rules\",\"settings\":{\"rules\":[]}}";
    final String uri = "/api/v1/supervisors";

    final EntityExchangeResult<String> first =
        send(HttpMethod.POST, uri, "Idempotency-Key", id, body);
    final EntityExchangeResult<String> again =
        send(HttpMethod.POST, uri, "Idempotency-Key", id, body);

    assertThat(first.getStatus().value()).as(first.getResponseBody()).isEqualTo(201);
    assertThat(again.getStatus().value()).isEqualTo(201);
    assertThat(again.getResponseBody()).isEqualTo(first.getResponseBody());
    assertThat(api.call("POST", uri, body).status()).isEqualTo(409);
    api.call("DELETE", uri + "/" + id, null);
  }
}
