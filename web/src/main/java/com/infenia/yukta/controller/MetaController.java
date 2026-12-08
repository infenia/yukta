// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.dto.response.ServerMeta;
import com.infenia.yukta.edition.EditionInfo;
import com.infenia.yukta.model.api.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** The version of the server and of its REST API; needs no key. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Edition API", description = "Edition, licence and features of this build")
@RequiredArgsConstructor
public class MetaController {

  /** The major version of the REST API. */
  private static final int API_VERSION = 1;

  /** The first release whose CLI calls {@code /api/v1}. */
  private static final String MIN_CLIENT = "0.1.0-alpha.6";

  /** The features of this build. */
  private final EditionInfo edition;

  /** The build's version, when the build provides build information. */
  private final ObjectProvider<BuildProperties> build;

  /**
   * Show the versions.
   *
   * @return the server version, API version, oldest client and features
   */
  @GetMapping("/meta")
  @Operation(
      summary = "Show the server and API version",
      description =
          "Returns the release of the server, the major version of the REST API, the oldest"
              + " yukta-cli release that works with it and its optional features. Needs no key.")
  public Mono<ApiResponse<ServerMeta>> show() {
    final BuildProperties info = build.getIfAvailable();
    final String version = info == null ? "unknown" : info.getVersion();
    return Mono.just(
        ApiResponse.success(
            200,
            "Versions retrieved",
            new ServerMeta(version, API_VERSION, MIN_CLIENT, edition.features())));
  }
}
