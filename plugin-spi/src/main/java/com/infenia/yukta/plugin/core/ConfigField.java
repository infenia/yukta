// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import lombok.Builder;
import org.jspecify.annotations.Nullable;

/**
 * One configuration parameter of a plugin, so a UI can render a form instead of a raw JSON editor.
 *
 * @param name the key in the node configuration map
 * @param type how the value is edited
 * @param required whether the plugin rejects a configuration without it
 * @param defaultValue the value used when the key is absent, or {@code null}
 * @param options the allowed values for {@link Type#ENUM}, otherwise empty
 * @param description one-line help text
 * @param label the name a form shows, or {@code null} for the {@code name}
 * @param placeholder an example shown in an empty input, or {@code null}
 * @param group the section of the form the field belongs to, or {@code null} for the main one
 * @param pattern a regular expression a text value must match, or {@code null}
 * @param min the smallest {@link Type#NUMBER} or {@link Type#DURATION} (in seconds), or {@code
 *     null}
 * @param max the largest {@link Type#NUMBER} or {@link Type#DURATION} (in seconds), or {@code null}
 * @since 0.1.0
 */
@Builder(toBuilder = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConfigField(
    String name,
    Type type,
    boolean required,
    @Nullable Object defaultValue,
    List<String> options,
    String description,
    @Nullable String label,
    @Nullable String placeholder,
    @Nullable String group,
    @Nullable String pattern,
    @Nullable Double min,
    @Nullable Double max) {

  /**
   * How a field is edited. Values may be added within a major version: a form that meets one it
   * does not know shows a text input.
   */
  public enum Type {
    /** Free text; variable expressions are allowed. */
    STRING,
    /** A number. */
    NUMBER,
    /** A true/false switch. */
    BOOLEAN,
    /** One of {@link ConfigField#options()}. */
    ENUM,
    /** A list of values. */
    LIST,
    /** A map of string keys to values. */
    MAP,
    /** An expression (SpEL or a template) shown in a monospace editor. */
    EXPRESSION,
    /** A credential; the value should be a {@code decrypted:<key>} reference. */
    SECRET,
    /** Any JSON value, edited as JSON. */
    JSON,
    /** A length of time such as {@code 30s}, {@code 5m} or {@code 500ms}. */
    DURATION,
    /** Source code or a long script, shown in a code editor. */
    CODE,
    /** A path to a file the node reads or writes. */
    FILE
  }

  /** Compact constructor to ensure immutability. */
  public ConfigField {
    options = options == null ? List.of() : List.copyOf(options);
  }

  /**
   * A field with no label, placeholder, group, pattern or range: the shape before those existed.
   *
   * @param name the key in the node configuration map
   * @param type how the value is edited
   * @param required whether the plugin rejects a configuration without it
   * @param defaultValue the value used when the key is absent, or {@code null}
   * @param options the allowed values for {@link Type#ENUM}, otherwise empty
   * @param description one-line help text
   */
  public ConfigField(
      final String name,
      final Type type,
      final boolean required,
      final Object defaultValue,
      final List<String> options,
      final String description) {
    this(
        name,
        type,
        required,
        defaultValue,
        options,
        description,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  /**
   * A required field.
   *
   * @param name the configuration key
   * @param type the edit type
   * @param description one-line help text
   * @return the field
   */
  public static ConfigField required(final String name, final Type type, final String description) {
    return new ConfigField(name, type, true, null, List.of(), description);
  }

  /**
   * An optional field.
   *
   * @param name the configuration key
   * @param type the edit type
   * @param defaultValue the value used when absent, or {@code null}
   * @param description one-line help text
   * @return the field
   */
  public static ConfigField optional(
      final String name, final Type type, final Object defaultValue, final String description) {
    return new ConfigField(name, type, false, defaultValue, List.of(), description);
  }

  /**
   * A field restricted to a set of values.
   *
   * @param name the configuration key
   * @param required whether the field is required
   * @param defaultValue the value used when absent, or {@code null}
   * @param description one-line help text
   * @param options the allowed values
   * @return the field
   */
  public static ConfigField choice(
      final String name,
      final boolean required,
      final String defaultValue,
      final String description,
      final String... options) {
    return new ConfigField(name, Type.ENUM, required, defaultValue, List.of(options), description);
  }
}
