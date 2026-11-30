// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.file;

import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.core.ConfigField;
import com.infenia.yukta.plugin.core.FailureMode;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.PluginDescriptor;
import com.infenia.yukta.plugin.core.PluginMetricsReporter;
import com.infenia.yukta.plugin.core.PluginTier;
import com.infenia.yukta.plugin.core.UiDesign;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/** Writes (or appends) the payload's text to a file inside a sandbox directory. */
@Component
public final class FileWritePlugin extends AbstractFilePlugin {

  /** Writes structured content marked as JSON. */
  private static final ObjectMapper JSON = new ObjectMapper();

  /** Default constructor without metrics. */
  public FileWritePlugin() {
    super(PluginMetricsReporter.NOOP);
  }

  /**
   * Spring constructor.
   *
   * @param reporterProvider optional metrics reporter
   */
  @Autowired
  public FileWritePlugin(final ObjectProvider<PluginMetricsReporter> reporterProvider) {
    super(reporterProvider.getIfAvailable(() -> PluginMetricsReporter.NOOP));
  }

  @Override
  public PluginDescriptor describe() {
    return new PluginDescriptor(
        "Writes or appends text to a file in a sandbox directory; passes the message through.",
        "Configure with:\n"
            + "- baseDir: sandbox directory (required); paths outside it are rejected.\n"
            + "- path: file relative to baseDir; defaults to the payload's 'path' field.\n"
            + "- contentField: payload field holding the text (default 'content'); a plain String"
            + " payload is written as is; other content is written as JSON when the message's"
            + " contentType is a JSON type.\n"
            + "- append: true to append a line instead of overwriting (default false).",
        Optional.of(new UiDesign("blue", "edit_document", "File Write", 140, 80)));
  }

  @Override
  public List<ConfigField> getConfigSchema() {
    return List.of(
        ConfigField.required(
            "baseDir", ConfigField.Type.STRING, "Sandbox directory; paths outside it are rejected"),
        ConfigField.optional(
            "path",
            ConfigField.Type.STRING,
            null,
            "File relative to baseDir (default: payload path)"),
        ConfigField.optional(
            "contentField", ConfigField.Type.STRING, "content", "Payload field holding the text"),
        ConfigField.optional(
            "append", ConfigField.Type.BOOLEAN, false, "Append a line instead of overwriting"),
        failureModeField());
  }

  @Override
  public PluginTier getTier() {
    return PluginTier.EXTENDED;
  }

  @Override
  public boolean isRestricted() {
    return true;
  }

  @Override
  public String getType() {
    return "FILE_WRITE";
  }

  @Override
  public Mono<Void> validateConfig(final NodeConfig config) {
    return Mono.fromRunnable(() -> {
      FileSandbox.baseDir(config);
      FailureMode.from(config.get(FAILURE_MODE));
    });
  }

  private static boolean isJson(final String mediaType) {
    return mediaType != null && (mediaType.endsWith("/json") || mediaType.endsWith("+json"));
  }

  @Override
  public Flux<Message<?>> process(final Flux<Message<?>> input, final NodeConfig config) {
    final boolean append = Boolean.TRUE.equals(config.get("append"));
    final String field = String.valueOf(config.getOrDefault("contentField", "content"));
    return perMessage(
        input,
        config,
        "file_write",
        message -> {
          final var file = FileSandbox.resolve(config, message.payload());
          final Object content =
              message.payload() instanceof Map<?, ?> map ? map.get(field) : message.payload();
          if (content == null) {
            throw new IllegalArgumentException("no content in payload." + field);
          }
          // structured content marked as JSON (an HTTP response body, say) is written as JSON
          final String text =
              content instanceof String || !isJson(message.contentType())
                  ? String.valueOf(content)
                  : JSON.writeValueAsString(content);
          Files.createDirectories(java.util.Objects.requireNonNull(file.getParent()));
          if (append) {
            Files.writeString(
                file,
                text + System.lineSeparator(),
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND,
                LinkOption.NOFOLLOW_LINKS);
          } else {
            Files.writeString(
                file,
                text,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
          }
          return message.withSourcePort("default");
        });
  }
}
