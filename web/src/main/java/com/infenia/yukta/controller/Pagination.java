// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.model.api.Page;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.function.Function;
import java.util.function.LongFunction;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.springframework.web.server.ServerWebInputException;

/** Cuts lists into pages: {@code ?limit=&cursor=} in, a {@link Page} out. The cursor is opaque. */
@UtilityClass
public class Pagination {

  /** Page size when the caller does not ask for one. */
  public static final int DEFAULT_LIMIT = 500;

  /** Largest page a caller may ask for. */
  public static final int MAX_LIMIT = 1_000;

  /**
   * The page size.
   *
   * @param limit what the caller asked for, or null
   * @return the size, with the usual default and maximum
   */
  public static int size(@Nullable final Integer limit) {
    return size(limit, DEFAULT_LIMIT, MAX_LIMIT);
  }

  /**
   * The page size of a list with its own bounds.
   *
   * @param limit what the caller asked for, or null
   * @param usual the size without a (positive) limit
   * @param max the largest size
   * @return the size
   */
  public static int size(@Nullable final Integer limit, final int usual, final int max) {
    return limit == null || limit < 1 ? usual : Math.min(limit, max);
  }

  /**
   * Cut one page out of an ordered list. The cursor names the last item seen and its place: when
   * that item has left the list meanwhile (a run that is no longer running), the page starts at the
   * place, so a live list may repeat an item but does not fail.
   *
   * @param all every item, in a stable order
   * @param size the page size
   * @param cursor the {@code nextCursor} of the page before, or null for the first page
   * @param idOf extracts an item's ID
   * @param <T> item type
   * @return the page
   * @throws ServerWebInputException (400) if the cursor is not one this server gave
   */
  public static <T> Page<T> page(
      final List<T> all,
      final int size,
      @Nullable final String cursor,
      final Function<T, String> idOf) {
    final int from = cursor == null ? 0 : start(all, decode(cursor), idOf);
    final int end = Math.min(all.size(), from + size);
    return new Page<>(
        all.subList(from, end),
        end < all.size() ? encode(end + ":" + idOf.apply(all.get(end - 1))) : null,
        all.size());
  }

  private static <T> int start(
      final List<T> all, final String position, final Function<T, String> idOf) {
    final int colon = position.indexOf(':');
    final long place = number(position.substring(0, Math.max(colon, 0)));
    final String id = position.substring(colon + 1);
    for (int i = 0; i < all.size(); i++) {
      if (idOf.apply(all.get(i)).equals(id)) {
        return i + 1;
      }
    }
    // the item is gone, so what came after it moved up by one
    return (int) Math.clamp(place - 1, 0, all.size());
  }

  /**
   * A page of a list that is read from a store by position.
   *
   * @param items the items read
   * @param next the position to continue from, or null on the last page
   * @param <T> item type
   * @return the page
   */
  public static <T> Page<T> after(final List<T> items, @Nullable final Object next) {
    return new Page<>(items, next == null ? null : encode(next.toString()), null);
  }

  /**
   * Reads a cursor that holds a number.
   *
   * @param cursor the cursor, or null
   * @param use what to do with the number
   * @param <R> the result
   * @return the result, or null without a cursor
   * @throws ServerWebInputException (400) if the cursor is not one this server gave
   */
  public static <R> @Nullable R numbered(@Nullable final String cursor, final LongFunction<R> use) {
    return cursor == null ? null : use.apply(number(decode(cursor)));
  }

  private static String encode(final String position) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(position.getBytes(StandardCharsets.UTF_8));
  }

  private static String decode(final String cursor) {
    try {
      return new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      throw unknown(e);
    }
  }

  private static long number(final String text) {
    try {
      return Long.parseLong(text);
    } catch (NumberFormatException e) {
      throw unknown(e);
    }
  }

  private static ServerWebInputException unknown(final Exception cause) {
    return new ServerWebInputException("Unknown cursor", null, cause);
  }
}
