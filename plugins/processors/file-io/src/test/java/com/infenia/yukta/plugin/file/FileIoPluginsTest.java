// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.file;

import static org.assertj.core.api.Assertions.assertThat;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.core.NodeConfig;
import com.infenia.yukta.plugin.core.PluginMetricsReporter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/** Tests for FileReadPlugin and FileWritePlugin. */
@NoArgsConstructor
@SuppressWarnings("PMD.TooManyMethods")
class FileIoPluginsTest {

  /** Test literal content. */
  private static final String CONTENT = "content";

  /** Config key. */
  private static final String BASE_DIR = "baseDir";

  /** Config key. */
  private static final String PATH = "path";

  /** Sandbox directory. */
  @TempDir /* default */ Path dir;

  /** Reader under test. */
  private final FileReadPlugin reader = new FileReadPlugin();

  /** Writer under test. */
  private final FileWritePlugin writer = new FileWritePlugin();

  private static Flux<Message<?>> messages(final Object payload) {
    return Flux.just(DefaultMessage.create(UUID.randomUUID(), payload));
  }

  @Test
  void write_thenRead_roundTrips() throws Exception {
    final Map<String, Object> config = Map.of(BASE_DIR, dir.toString(), PATH, "sub/a.txt");
    StepVerifier.create(writer.process(messages(Map.of(CONTENT, "hello")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();
    assertThat(Files.readString(dir.resolve("sub/a.txt"))).isEqualTo("hello");
    StepVerifier.create(reader.process(messages(Map.of()), NodeConfig.of(config)))
        .assertNext(m -> assertThat(((Map<?, ?>) m.payload()).get(CONTENT)).isEqualTo("hello"))
        .verifyComplete();
  }

  @Test
  void read_marksTheContentWithTheFilesMediaType() throws Exception {
    Files.writeString(dir.resolve("a.txt"), "hi");
    StepVerifier.create(
            reader.process(
                messages(Map.of()), NodeConfig.of(Map.of(BASE_DIR, dir.toString(), PATH, "a.txt"))))
        .assertNext(m -> assertThat(m.contentType()).isNotBlank())
        .verifyComplete();
  }

  @Test
  void write_structuredContentMarkedAsJsonIsWrittenAsJson() throws Exception {
    final Map<String, Object> config = Map.of(BASE_DIR, dir.toString());
    final Map<String, Object> content = Map.of("a", 1);
    for (final String type : List.of("application/json", "application/problem+json")) {
      StepVerifier.create(
              writer.process(
                  Flux.just(
                      DefaultMessage.create(null, Map.of(PATH, "j.json", CONTENT, content))
                          .withContentType(type)),
                  NodeConfig.of(config)))
          .expectNextCount(1)
          .verifyComplete();
      assertThat(Files.readString(dir.resolve("j.json"))).isEqualTo("{\"a\":1}");
    }
    for (final String type : java.util.Arrays.asList("text/plain", null)) {
      StepVerifier.create(
              writer.process(
                  Flux.just(
                      DefaultMessage.create(null, Map.of(PATH, "m.txt", CONTENT, content))
                          .withContentType(type)),
                  NodeConfig.of(config)))
          .expectNextCount(1)
          .verifyComplete();
      assertThat(Files.readString(dir.resolve("m.txt"))).isEqualTo("{a=1}");
    }
  }

  @Test
  void write_append_andStringPayloadAndPayloadPath() throws Exception {
    final Map<String, Object> config = Map.of(BASE_DIR, dir.toString(), "append", true);
    StepVerifier.create(
            writer.process(messages(Map.of(PATH, "l.log", CONTENT, "one")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();
    final Map<String, Object> fixed =
        Map.of(BASE_DIR, dir.toString(), PATH, "l.log", "append", true);
    StepVerifier.create(writer.process(messages("two"), NodeConfig.of(fixed)))
        .expectNextCount(1)
        .verifyComplete();
    assertThat(Files.readAllLines(dir.resolve("l.log"))).containsExactly("one", "two");
  }

  @Test
  void traversalAndMissingInputsAreRejected() {
    final Map<String, Object> evil = Map.of(BASE_DIR, dir.toString(), PATH, "../x.txt");
    StepVerifier.create(reader.process(messages(Map.of()), NodeConfig.of(evil)))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(
            reader.process(messages(Map.of()), NodeConfig.of(Map.of(BASE_DIR, dir.toString()))))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(
            writer.process(
                messages(Map.of("other", 1)),
                NodeConfig.of(Map.of(BASE_DIR, dir.toString(), PATH, "a"))))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void symlinkOutOfSandboxIsRejected(@TempDir /* default */ final Path outside) throws Exception {
    Files.writeString(outside.resolve("secret.txt"), "secret");
    Files.createSymbolicLink(dir.resolve("link"), outside);
    final Map<String, Object> config = Map.of(BASE_DIR, dir.toString(), PATH, "link/secret.txt");
    StepVerifier.create(reader.process(messages(Map.of()), NodeConfig.of(config)))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(writer.process(messages(Map.of(CONTENT, "x")), NodeConfig.of(config)))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void lastLinkInThePathIsNotFollowed() throws Exception {
    Files.writeString(dir.resolve("real.txt"), "data");
    Files.createSymbolicLink(dir.resolve("alias.txt"), dir.resolve("real.txt"));
    final Map<String, Object> config = Map.of(BASE_DIR, dir.toString(), PATH, "alias.txt");

    StepVerifier.create(reader.process(messages(Map.of()), NodeConfig.of(config)))
        .expectError()
        .verify();
    StepVerifier.create(writer.process(messages(Map.of(CONTENT, "x")), NodeConfig.of(config)))
        .expectError()
        .verify();
    assertThat(Files.readString(dir.resolve("real.txt"))).isEqualTo("data");
  }

  @Test
  void operatorRootLimitsEveryBaseDir(@TempDir /* default */ final Path elsewhere)
      throws Exception {
    System.setProperty(FileSandbox.ROOT_PROPERTY, dir.toString());
    try {
      final Map<String, Object> inside = Map.of(BASE_DIR, dir.resolve("sub").toString());
      final Map<String, Object> outside = Map.of(BASE_DIR, elsewhere.toString());
      StepVerifier.create(reader.validateConfig(NodeConfig.of(inside))).verifyComplete();
      System.setProperty(FileSandbox.ROOT_PROPERTY, " ");
      StepVerifier.create(reader.validateConfig(NodeConfig.of(outside))).verifyComplete();
      System.setProperty(FileSandbox.ROOT_PROPERTY, dir.toString());
      StepVerifier.create(
              writer.process(
                  messages(Map.of(CONTENT, "ok", PATH, "ok.txt")), NodeConfig.of(inside)))
          .expectNextCount(1)
          .verifyComplete();
      assertThat(Files.readString(dir.resolve("sub/ok.txt"))).isEqualTo("ok");
      StepVerifier.create(reader.validateConfig(NodeConfig.of(outside)))
          .expectErrorMessage(
              "baseDir " + elsewhere + " is outside the operator's root (yukta.files.allowed-root)")
          .verify();
      StepVerifier.create(
              writer.process(messages(Map.of(CONTENT, "x", PATH, "a.txt")), NodeConfig.of(outside)))
          .expectError(IllegalArgumentException.class)
          .verify();
    } finally {
      System.clearProperty(FileSandbox.ROOT_PROPERTY);
    }
  }

  @Test
  void baseDirLinkedOutOfTheRootIsRefused(@TempDir /* default */ final Path elsewhere)
      throws Exception {
    Files.writeString(elsewhere.resolve("x.txt"), "x");
    Files.createSymbolicLink(dir.resolve("jump"), elsewhere);
    System.setProperty(FileSandbox.ROOT_PROPERTY, dir.toString());
    try {
      StepVerifier.create(
              reader.process(
                  messages(Map.of(PATH, "x.txt")),
                  NodeConfig.of(Map.of(BASE_DIR, dir.resolve("jump").toString()))))
          .expectError(IllegalArgumentException.class)
          .verify();
    } finally {
      System.clearProperty(FileSandbox.ROOT_PROPERTY);
    }
  }

  @Test
  void metadataAndConfigValidation() {
    assertThat(reader.getType()).isEqualTo("FILE_READ");
    assertThat(writer.getType()).isEqualTo("FILE_WRITE");
    assertThat(reader.describe().usagePattern()).contains(BASE_DIR);
    assertThat(writer.describe().usagePattern()).contains("append");
    final Map<String, Object> valid = Map.of(BASE_DIR, dir.toString());
    StepVerifier.create(reader.validateConfig(NodeConfig.of(valid))).verifyComplete();
    StepVerifier.create(writer.validateConfig(NodeConfig.of(valid))).verifyComplete();
    StepVerifier.create(reader.validateConfig(NodeConfig.of(Map.of())))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(writer.validateConfig(NodeConfig.of(Map.of(BASE_DIR, " "))))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void describe_readerProvidesNodeDesign() {
    assertThat(reader.describe().uiDesign())
        .hasValueSatisfying(design -> {
          assertThat(design.label()).isNotBlank();
          assertThat(design.width()).isEqualTo(140);
          assertThat(design.height()).isEqualTo(80);
        });
  }

  @Test
  void describe_writerProvidesNodeDesign() {
    assertThat(writer.describe().uiDesign())
        .hasValueSatisfying(design -> {
          assertThat(design.label()).isNotBlank();
          assertThat(design.width()).isEqualTo(140);
          assertThat(design.height()).isEqualTo(80);
        });
  }

  @Test
  void nonObjectPayloadWithoutConfiguredPath_isRejected() {
    StepVerifier.create(
            reader.process(messages("text"), NodeConfig.of(Map.of(BASE_DIR, dir.toString()))))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void read_overMaxBytesFails() throws Exception {
    Files.writeString(dir.resolve("big.txt"), "0123456789");
    final Map<String, Object> config =
        Map.of(BASE_DIR, dir.toString(), PATH, "big.txt", "maxBytes", 5);
    StepVerifier.create(reader.process(messages(Map.of()), NodeConfig.of(config)))
        .expectError(IllegalArgumentException.class)
        .verify();
    StepVerifier.create(
            reader.validateConfig(NodeConfig.of(Map.of(BASE_DIR, dir.toString(), "maxBytes", 0))))
        .expectError(IllegalArgumentException.class)
        .verify();
  }

  @Test
  void read_continueModeRoutesMissingFileToErrorPort() {
    final Map<String, Object> config =
        Map.of(BASE_DIR, dir.toString(), PATH, "nope.txt", "failureMode", "CONTINUE");
    StepVerifier.create(reader.process(messages(Map.of()), NodeConfig.of(config)))
        .assertNext(m -> assertThat(m.sourcePort()).isEqualTo("error"))
        .verifyComplete();
    assertThat(reader.getOutputPorts(NodeConfig.of(config))).containsExactly("default", "error");
    assertThat(reader.isBlocking()).isTrue();
  }

  private static ObjectProvider<PluginMetricsReporter> provider(final PluginMetricsReporter value) {
    final StaticListableBeanFactory factory = new StaticListableBeanFactory();
    factory.addBean("reporter", value);
    return factory.getBeanProvider(PluginMetricsReporter.class);
  }

  @Test
  void springConstructorsReportMetricsForReadAndWrite() throws Exception {
    final List<String> counts = new ArrayList<>();
    final var provider = provider((node, metric, tag) -> counts.add(metric + ":" + tag));
    final Map<String, Object> config = Map.of(BASE_DIR, dir.toString(), PATH, "m.txt");
    StepVerifier.create(
            new FileWritePlugin(provider)
                .process(messages(Map.of(CONTENT, "x")), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();
    StepVerifier.create(
            new FileReadPlugin(provider).process(messages(Map.of()), NodeConfig.of(config)))
        .expectNextCount(1)
        .verifyComplete();
    assertThat(counts).containsExactly("file_write:OK", "file_read:OK");
    final var empty = new StaticListableBeanFactory().getBeanProvider(PluginMetricsReporter.class);
    assertThat(new FileReadPlugin(empty).isBlocking()).isTrue();
    assertThat(new FileWritePlugin(empty).isBlocking()).isTrue();
    assertThat(writer.getOutputPorts(NodeConfig.of(Map.of()))).containsExactly("default");
    StepVerifier.create(writer.validateConfig(NodeConfig.of(Map.of(BASE_DIR, dir.toString()))))
        .verifyComplete();
  }

  @Test
  void tierAndRestriction() {
    assertThat(reader.getTier()).isEqualTo(com.infenia.yukta.plugin.core.PluginTier.EXTENDED);
    assertThat(reader.isRestricted()).isEqualTo(true);
    assertThat(writer.getTier()).isEqualTo(com.infenia.yukta.plugin.core.PluginTier.EXTENDED);
    assertThat(writer.isRestricted()).isTrue();
  }
}
