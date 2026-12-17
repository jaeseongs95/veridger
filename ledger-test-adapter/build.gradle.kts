// File-only JUnit 5 / JUnit Platform test client adapter: writes Veridger test manifest v2 (NDJSON) and result files
// with zero network calls and zero runtime dependencies outside the user's test classpath.
// Production classes are compiled to Java 17 bytecode using Java 11 source syntax so projects on Java 17+ can load
// the jar directly and Java 11 builds can compile the same sources against JUnit Platform 1.x.
plugins {
    id("veridger.java-module")
}

dependencies {
    compileOnly("org.junit.platform:junit-platform-launcher")

    testImplementation("org.junit.platform:junit-platform-launcher")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation(project(":ledger-domain"))
    testImplementation(project(":ledger-application"))
    testImplementation(project(":ledger-attestation"))
    // The shared architecture and source rules (package org.veridger.testing) of the test platform.
    testImplementation(project(":ledger-test-platform"))
    testImplementation(testFixtures(project(":ledger-files")))
    testImplementation(libs.archunit)
}

tasks.named<JavaCompile>("compileJava") {
    options.release = 17
}

tasks.jar {
    archiveFileName = "ledger-test-adapter.jar"
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.test {
    useJUnitPlatform {
        excludeTags("veridger-fixture")
    }
    systemProperty("veridger.repo.root", rootProject.layout.projectDirectory.asFile.absolutePath)
    systemProperty("veridger.adapter.classes", sourceSets.main.get().java.classesDirectory.get().asFile.absolutePath)
    inputs.files(rootProject.fileTree(rootProject.layout.projectDirectory) {
        include("adapters/**", "build.gradle.kts", "docs/test-adapters.md", "docs/test-adapters.ko.md")
        exclude("**/__pycache__/**", "**/*.pyc", "**/build/**")
    }).withPropertyName("adapterTrees").withPathSensitivity(PathSensitivity.RELATIVE)
}
