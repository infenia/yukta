// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.dto.response.ActivityHistoryEntry;
import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.model.api.Page;
import com.infenia.yukta.service.activity.ActivityStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/** Past events of the activity feed. */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Events API", description = "Execution events")
public class ActivityHistoryController {

  private static final int MAX_LIMIT = 500;

  private final ActivityStore store;
  private final ObjectMapper mapper;

  /**
   * List past events, newest first.
   *
   * @param limit how many, 1 to 500
   * @param cursor {@code nextCursor} of the previous page, or null for the newest
   * @param type only these kinds, comma-separated (see {@code /api/v1/events/stream})
   * @param severity only these severities, comma-separated
   * @return the events
   */
  @GetMapping("/events/history")
  @Operation(
      summary = "List past events",
      description =
          "The newest events of the activity feed, kept in memory or, with PostgreSQL, durably."
              + " Log lines are not kept. Paged with limit and cursor.")
  public Mono<ApiResponse<Page<ActivityHistoryEntry>>> history(
      @RequestParam(defaultValue = "100") final int limit,
      @Parameter(description = "nextCursor of the previous page") @RequestParam(required = false)
          final String cursor,
      @RequestParam(required = false) final String type,
      @RequestParam(required = false) final String severity) {
    final int size = Math.clamp(limit, 1, MAX_LIMIT);
    return store
        .newest(
            split(type, false),
            split(severity, true),
            Pagination.numbered(cursor, seq -> seq),
            size)
        .map(e -> new ActivityHistoryEntry(e.seq(), mapper.readTree(e.json())))
        .collectList()
        .map(list ->
            ApiResponse.success(
                200,
                "Events retrieved",
                Pagination.after(list, list.size() < size ? null : list.getLast().seq())));
  }

  private static Set<String> split(final String csv, final boolean upper) {
    if (csv == null || csv.isBlank()) {
      return Set.of();
    }
    return java.util.Arrays.stream(
            (upper ? csv.toUpperCase(java.util.Locale.ROOT) : csv).split(","))
        .map(String::strip)
        .collect(java.util.stream.Collectors.toUnmodifiableSet());
  }
}
