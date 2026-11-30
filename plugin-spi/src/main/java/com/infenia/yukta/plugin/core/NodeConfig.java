// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.core;

import java.time.Duration;
import java.util.AbstractMap;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The configuration of one node, as the engine hands it to a plugin: a read-only map of the keys
 * the workflow sets, plus typed reads that do the usual conversions. Being a {@link Map}, it works
 * wherever code reads a configuration map; the typed reads are where new conveniences go, so the
 * plugin methods never change shape again.
 *
 * @since 0.1.0
 */
public final class NodeConfig extends AbstractMap<String, Object> {

  /** A node without configuration. */
  public static final NodeConfig EMPTY = new NodeConfig(Map.of());

  private static final Pattern DURATION_TEXT = Pattern.compile("(\\d+)\\s*(ms|s|m|h)?");

  private final Map<String, Object> settings;

  private NodeConfig(final Map<String, Object> settings) {
    super();
    this.settings = settings;
  }

  /**
   * A node configuration holding a copy of the given values; {@code null} values are kept.
   *
   * @param values the configuration, or {@code null} for none
   * @return the configuration
   */
  @SuppressWarnings("PMD.ShortMethodName") // Map.of, List.of, NodeConfig.of
  public static NodeConfig of(final @Nullable Map<String, ?> values) {
    if (values instanceof NodeConfig config) {
      return config;
    }
    if (values == null || values.isEmpty()) {
      return EMPTY;
    }
    return new NodeConfig(Collections.unmodifiableMap(new LinkedHashMap<>(values)));
  }

  @Override
  public Set<Entry<String, Object>> entrySet() {
    return settings.entrySet();
  }

  @Override
  public @Nullable Object get(final Object key) {
    return settings.get(key);
  }

  @Override
  public boolean containsKey(final Object key) {
    return settings.containsKey(key);
  }

  /**
   * A text value; a number or a boolean is written as text.
   *
   * @param key the key
   * @return the text, or empty when absent or not a scalar
   */
  public Optional<String> text(final String key) {
    final Object value = settings.get(key);
    return value instanceof String || value instanceof Number || value instanceof Boolean
        ? Optional.of(value.toString())
        : Optional.empty();
  }

  /**
   * A number; text that parses as one counts.
   *
   * @param key the key
   * @return the number, or empty when absent or not a number
   */
  public Optional<Double> number(final String key) {
    final Object value = settings.get(key);
    if (value instanceof Number number) {
      return Optional.of(number.doubleValue());
    }
    if (value instanceof String text) {
      try {
        return Optional.of(Double.parseDouble(text.strip()));
      } catch (final NumberFormatException e) {
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  /**
   * A switch: {@code true}, or the text {@code "true"} in any case.
   *
   * @param key the key
   * @param fallback the value when absent
   * @return the value
   */
  public boolean flag(final String key, final boolean fallback) {
    final Object value = settings.get(key);
    if (value instanceof Boolean bool) {
      return bool;
    }
    return value instanceof String text ? Boolean.parseBoolean(text.strip()) : fallback;
  }

  /**
   * A length of time: {@code 500ms}, {@code 30s}, {@code 5m}, {@code 2h}, or a plain number of
   * seconds.
   *
   * @param key the key
   * @return the duration, or empty when absent or unreadable
   */
  public Optional<Duration> duration(final String key) {
    final Object value = settings.get(key);
    if (value instanceof Number number) {
      return Optional.of(Duration.ofMillis(Math.round(number.doubleValue() * 1000)));
    }
    if (!(value instanceof String text)) {
      return Optional.empty();
    }
    final Matcher m = DURATION_TEXT.matcher(text.strip());
    if (!m.matches()) {
      return Optional.empty();
    }
    final long amount = Long.parseLong(m.group(1));
    final String unit = m.group(2) == null ? "s" : m.group(2);
    return Optional.of(
        switch (unit) {
          case "ms" -> Duration.ofMillis(amount);
          case "m" -> Duration.ofMinutes(amount);
          case "h" -> Duration.ofHours(amount);
          default -> Duration.ofSeconds(amount);
        });
  }

  /**
   * A list value.
   *
   * @param key the key
   * @return the list, empty when absent or not a list
   */
  public List<?> list(final String key) {
    return settings.get(key) instanceof List<?> list ? list : List.of();
  }

  /**
   * A nested object, as a node configuration of its own.
   *
   * @param key the key
   * @return the object, {@link #EMPTY} when absent or not an object
   */
  @SuppressWarnings("unchecked")
  public NodeConfig section(final String key) {
    return settings.get(key) instanceof Map<?, ?> map ? of((Map<String, ?>) map) : EMPTY;
  }
}
