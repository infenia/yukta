// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
plugins {
    id("com.infenia.yukta.library-conventions")
    id("com.infenia.yukta.spi-compat-conventions")
}

dependencies {
    api(libs.reactor.core)
    implementation("org.slf4j:slf4j-api")
    // @JsonAlias keeps checkpoints written before formatIndicator became contentType readable
    implementation("com.fasterxml.jackson.core:jackson-annotations") // the debug log of dropped null headers
}

coverageConfig {
}
