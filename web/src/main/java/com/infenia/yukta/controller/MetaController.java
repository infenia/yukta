// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.dto.response.ServerMeta;
import com.infenia.yukta.edition.EditionInfo;
import com.infenia.yukta.model.api.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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
public class MetaController {

  /** The major version of the REST API. */
  private static final int API_VERSION = 1;

  /** The first release whose CLI calls {@code /api/v1}. */
  private static final String MIN_CLIENT = "0.1.0-alpha.6";

  private final ServerMeta meta;

  /**
   * Reads the version and the features once.
   *
   * @param edition the features of this build
   * @param build the build's version, when the build provides build information
   */
  public MetaController(final EditionInfo edition, final ObjectProvider<BuildProperties> build) {
    final BuildProperties info = build.getIfAvailable();
    this.meta =
        new ServerMeta(
            info == null ? "unknown" : info.getVersion(),
            API_VERSION,
            MIN_CLIENT,
            edition.features());
  }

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
    return Mono.just(ApiResponse.success(200, "Versions retrieved", meta));
  }
}
