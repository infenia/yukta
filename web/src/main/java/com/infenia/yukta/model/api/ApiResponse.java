// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * The envelope of a successful answer; an error is a {@link Problem}.
 *
 * @param <T> the type of the response data
 * @param timestamp the time the response was generated
 * @param status the HTTP status code
 * @param message a human-readable message
 * @param data the response data
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@Schema(description = "The envelope of a successful answer")
public record ApiResponse<T>(
    @Schema(description = "The time the response was generated") Instant timestamp,
    @Schema(description = "The HTTP status code", example = "200") int status,
    @Schema(description = "A human-readable message", example = "Operation successful")
        String message,
    @JsonInclude(Include.NON_NULL) @Schema(description = "The response data") T data) {

  /**
   * Create a successful response.
   *
   * @param <T> the data type
   * @param status the HTTP status
   * @param message the success message
   * @param data the success data
   * @return a successful ApiResponse
   */
  public static <T> ApiResponse<T> success(final int status, final String message, final T data) {
    return new ApiResponse<>(Instant.now(), status, message, data);
  }
}
