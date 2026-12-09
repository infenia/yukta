// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
plugins {
    id("com.infenia.yukta.library-conventions")
    `java-test-fixtures`
}

dependencies {
    api(libs.reactor.core)
    api("jakarta.annotation:jakarta.annotation-api")
    implementation(libs.jackson.databind)
    api(project(":messaging"))

    // validates the plugin wire schemas (schema/plugin/v1)
    testImplementation(libs.mcp.json.jackson3)

    testFixturesImplementation(project(":messaging"))
    testFixturesImplementation(libs.reactor.core)
    // PluginConformance (test fixtures) watches the logs for leaked secrets
    testFixturesImplementation("ch.qos.logback:logback-classic")
}

coverageConfig {
}

// E7: the SPI stays binary- and source-compatible with the frozen baseline jar. After a deliberate
// break (a new major only), refresh the baseline with `yk gradle :plugin-spi:updateSpiBaseline`.
val japicmp: Configuration by configurations.creating
dependencies { japicmp("com.github.siom79.japicmp:japicmp:0.28.0:jar-with-dependencies") { isTransitive = false } }
val spiCompat by tasks.registering(JavaExec::class) {
    description = "Fails on a binary or source break of the SPI against baseline/plugin-spi.jar."
    group = "verification"
    val spiBaseline = layout.projectDirectory.file("baseline/plugin-spi.jar")
    val newJar = tasks.jar.flatMap { it.archiveFile }
    val libs: FileCollection = configurations.runtimeClasspath.get()
    val report = layout.buildDirectory.file("reports/spi-compat.html")
    inputs.file(spiBaseline)
    inputs.file(newJar)
    inputs.files(libs)
    outputs.file(report)
    classpath = japicmp
    mainClass = "japicmp.JApiCmp"
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "--old", spiBaseline.asFile.path, "--new", newJar.get().asFile.path,
            "--old-classpath", libs.asPath, "--new-classpath", libs.asPath,
            "--only-modified", "--error-on-binary-incompatibility", "--error-on-source-incompatibility",
            "--html-file", report.get().asFile.path,
        )
    })
}
tasks.check { dependsOn(spiCompat) }
tasks.register<Copy>("updateSpiBaseline") {
    description = "Freezes the current SPI jar as baseline/plugin-spi.jar."
    from(tasks.jar)
    into(layout.projectDirectory.dir("baseline"))
    rename { "plugin-spi.jar" }
}
