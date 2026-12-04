// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
plugins {
    id("com.infenia.yukta.library-conventions")
}

dependencies {
    api(project(":plugin-spi"))
    api(libs.spring.expression)
    implementation("org.springframework:spring-context")
    implementation(libs.jackson.databind)
}

coverageConfig {
}
