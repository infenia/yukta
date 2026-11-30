// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
plugins {
    id("com.infenia.yukta.library-conventions")
}

dependencies {
    api(libs.reactor.core)
    implementation("org.slf4j:slf4j-api") // the debug log of dropped null headers
}

coverageConfig {
}
