// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
plugins {
    java
}

val japicmp: Configuration by configurations.creating
dependencies { japicmp("com.github.siom79.japicmp:japicmp:0.28.0:jar-with-dependencies") { isTransitive = false } }
val spiCompat by tasks.registering(JavaExec::class) {
    description = "Fails on a binary or source break against baseline/${project.name}.jar."
    group = "verification"
    val baseline = layout.projectDirectory.file("baseline/${project.name}.jar")
    val newJar = tasks.jar.flatMap { it.archiveFile }
    val libs: FileCollection = configurations.runtimeClasspath.get()
    val report = layout.buildDirectory.file("reports/spi-compat.html")
    inputs.file(baseline)
    inputs.file(newJar)
    inputs.files(libs)
    outputs.file(report)
    classpath = japicmp
    mainClass = "japicmp.JApiCmp"
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "--old", baseline.asFile.path, "--new", newJar.get().asFile.path,
            "--old-classpath", libs.asPath, "--new-classpath", libs.asPath,
            "--only-modified", "--error-on-binary-incompatibility", "--error-on-source-incompatibility",
            "--html-file", report.get().asFile.path,
        )
    })
}
tasks.check { dependsOn(spiCompat) }
tasks.register<Copy>("updateSpiBaseline") {
    val jarName = "${project.name}.jar"
    description = "Freezes the current jar as baseline/$jarName."
    from(tasks.jar)
    into(layout.projectDirectory.dir("baseline"))
    rename { jarName }
}
