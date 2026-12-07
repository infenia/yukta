// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
plugins {
    id("com.infenia.yukta.library-conventions")
}


dependencies {
    api(project(":messaging"))
    implementation(project(":plugin-spi"))
    implementation(project(":plugin-support"))
    implementation(libs.spring.boot.starter.webflux)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.caffeine)
    implementation(libs.spring.ai.client.chat)
    implementation(libs.spring.ai.openai)
    implementation(libs.spring.ai.anthropic)
    implementation(libs.spring.ai.ollama)
}

coverageConfig {
}
