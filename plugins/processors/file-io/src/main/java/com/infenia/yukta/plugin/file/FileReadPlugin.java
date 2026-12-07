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
import com.infenia.yukta.plugin.util.ConfigValidation;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Reads a UTF-8 text file inside a sandbox directory and emits {@code {path, content}}. */
@Component
public final class FileReadPlugin extends AbstractFilePlugin {

  /** Largest file read unless {@code maxBytes} says otherwise (10 MiB). */
  private static final long DEFAULT_MAX_BYTES = 10L * 1024 * 1024;

  /** Default constructor without metrics. */
  public FileReadPlugin() {
    super(PluginMetricsReporter.NOOP);
  }

  /**
   * Spring constructor.
   *
   * @param reporterProvider optional metrics reporter
   */
  @Autowired
  public FileReadPlugin(final ObjectProvider<PluginMetricsReporter> reporterProvider) {
    super(reporterProvider.getIfAvailable(() -> PluginMetricsReporter.NOOP));
  }

  @Override
  public PluginDescriptor describe() {
    return new PluginDescriptor(
        "Reads a UTF-8 text file from a sandbox directory.",
        "Configure with:\n"
            + "- baseDir: sandbox directory (required); paths outside it are rejected.\n"
            + "- path: file relative to baseDir; defaults to the payload's 'path' field.\n"
            + "- maxBytes: largest readable file (default 10 MiB).\n"
            + "- failureMode: ERROR (default) or CONTINUE (routes to the error port).\n"
            + "Emits {path, content}; contentType is the file's media type (text/plain when"
            + " unknown).",
        Optional.of(new UiDesign("blue", "description", "File Read", 140, 80)));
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
            "maxBytes", ConfigField.Type.NUMBER, DEFAULT_MAX_BYTES, "Largest file read, in bytes"),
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
    return "FILE_READ";
  }

  @Override
  public Mono<Void> validateConfig(final NodeConfig config) {
    return Mono.fromRunnable(() -> {
      FileSandbox.baseDir(config);
      ConfigValidation.positiveLong(config, "maxBytes", DEFAULT_MAX_BYTES);
      FailureMode.from(config.get(FAILURE_MODE));
    });
  }

  @Override
  public Flux<Message<?>> process(final Flux<Message<?>> input, final NodeConfig config) {
    final long maxBytes = ConfigValidation.positiveLong(config, "maxBytes", DEFAULT_MAX_BYTES);
    return perMessage(
        input,
        config,
        "file_read",
        message -> {
          final var file = FileSandbox.resolve(config, message.payload());
          return message
              .withPayload(Map.of("path", file.toString(), "content", readBounded(file, maxBytes)))
              .withContentType(mediaType(file))
              .withSourcePort("default");
        });
  }

  /** The file's media type as the platform guesses it, else text: the content is read as text. */
  private static String mediaType(final Path file) throws IOException {
    return java.util.Objects.requireNonNullElse(Files.probeContentType(file), "text/plain");
  }

  /** Reads at most maxBytes + 1 bytes, so a file that grows mid-read still can't exceed the cap. */
  private static String readBounded(final Path file, final long maxBytes) throws IOException {
    try (InputStream stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      final byte[] bytes = stream.readNBytes((int) Math.min(maxBytes + 1, Integer.MAX_VALUE - 8));
      if (bytes.length > maxBytes) {
        throw new IllegalArgumentException("file larger than maxBytes (" + maxBytes + "): " + file);
      }
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }
  }
}
