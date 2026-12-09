// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.execution;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.infenia.yukta.plugin.control.RunStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Map;
import lombok.With;
import org.jspecify.annotations.Nullable;

/** Represents the progress of a single node within a workflow DAG. */
public record TaskProgress(
    String nodeId,
    String module,
    RunStatus status,
    @Schema(nullable = true) @Nullable Instant startTime,
    @Schema(nullable = true) @Nullable Instant endTime,
    Map<String, Object> metadata,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable @With Breakpoint breakpoint,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable @With NodeControlState controlState) {

  /**
   * A condition that pauses the node: when the value at {@code field} equals {@code equals}.
   *
   * @param field {@code payload}, {@code payload.a.b} or {@code metadata.key}
   * @param equals the text the value must equal
   */
  public record Breakpoint(String field, String equals) {}

  /**
   * A node's progress without a breakpoint or a control state.
   *
   * @param nodeId node identifier
   * @param module module name
   * @param status task status
   * @param startTime start time
   * @param endTime end time
   * @param metadata task metadata
   */
  public TaskProgress(
      final String nodeId,
      final String module,
      final RunStatus status,
      final @Nullable Instant startTime,
      final @Nullable Instant endTime,
      final Map<String, Object> metadata) {
    this(nodeId, module, status, startTime, endTime, metadata, null, null);
  }

  /**
   * Compact constructor to ensure metadata is immutable.
   *
   * @param nodeId node identifier
   * @param module module name
   * @param status task status
   * @param startTime start time
   * @param endTime end time
   * @param metadata task metadata
   * @param breakpoint the active breakpoint, or null
   * @param controlState what an operator last did to the node, or null
   */
  public TaskProgress {
    metadata = metadata != null ? Map.copyOf(metadata) : Map.of();
  }
}
