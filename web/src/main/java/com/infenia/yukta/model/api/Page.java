// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of a list.
 *
 * @param <T> the type of the items
 * @param items the items of this page
 * @param nextCursor pass it as {@code cursor} to read the next page; null on the last page
 * @param total how many items the whole list has, or null when that is not counted
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "One page of a list")
public record Page<T>(
    @Schema(description = "The items of this page", requiredMode = Schema.RequiredMode.REQUIRED)
        List<T> items,
    @Schema(description = "Pass it as cursor to read the next page; absent on the last page")
        @Nullable String nextCursor,
    @Schema(description = "How many items the whole list has; absent when that is not counted")
        @Nullable Integer total) {

  /** Compact constructor that copies the items. */
  public Page {
    items = List.copyOf(items);
  }

  /**
   * The same page with its items in another form.
   *
   * @param other the items
   * @param <R> their type
   * @return the page
   */
  public <R> Page<R> withItems(final List<R> other) {
    return new Page<>(other, nextCursor, total);
  }
}
