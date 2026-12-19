plugins {
    id("veridger.java-module")
}

dependencies {
    testImplementation(project(":ledger-domain"))
    testImplementation(project(":ledger-attestation"))
    testImplementation(project(":ledger-files"))
    testImplementation(project(":ledger-web"))
    testImplementation(project(":ledger-database"))
    testImplementation(project(":ledger-application"))
    testImplementation(project(":ledger-mcp-server"))
    testImplementation(project(":ledger-admin-web"))
    testImplementation(project(":ledger-cli"))
    testImplementation(project(":ledger-seed"))
    testImplementation(project(":ledger-hook-client"))
    testImplementation(project(":ledger-client-hook"))
    testImplementation(project(":ledger-migrate-1x"))
    testImplementation(project(":ledger-test-adapter"))

    // The shared architecture and source rules (package org.veridger.testing) of the test platform.
    testImplementation(project(":ledger-test-platform"))
    testImplementation(testFixtures(project(":ledger-attestation")))
    testImplementation(libs.archunit)
    testImplementation("org.springframework.boot:spring-boot-starter")
    testImplementation("org.springframework:spring-tx")
}

tasks.named<Test>("test") {
    inputs.files(rootProject.fileTree(rootProject.layout.projectDirectory) {
        include(
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradle/libs.versions.toml",
            "*/build.gradle.kts",
            "*/src/**/*.java",
            "*/src/**/*.sql",
            "*/src/**/*.html",
            "*/src/**/*.js",
            "*/src/**/*.css",
            "*/src/**/*.properties",
            "deploy/**",
            ".github/**",
            "docs/**",
        )
        exclude("**/build/**", "**/.gradle/**")
    }).withPropertyName("repoWideArchInputs").withPathSensitivity(PathSensitivity.RELATIVE)
}
