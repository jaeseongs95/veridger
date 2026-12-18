// File-only JUnit 5 / JUnit Platform test client adapter: writes Veridger test manifest v2 (NDJSON) and result files
// with zero network calls and zero runtime dependencies outside the user's test classpath.
// Production classes are compiled to Java 17 bytecode using Java 11 source syntax so projects on Java 17+ can load
// the jar directly and Java 11 builds can compile the same sources against JUnit Platform 1.x.
plugins {
    id("veridger.java-module")
}

dependencies {
    compileOnly("org.junit.platform:junit-platform-launcher")

    // The tests by size: src/test (small) runs the listener and the discovery in the JVM of the test on temporary folders;
    // src/repositoryScanTest reads the adapters of the other languages and their documents in the repository, and runs the
    // regression suite of the JavaScript adapter when a JavaScript runtime is there.
    for (suite in listOf("testImplementation", "repositoryScanTestImplementation")) {
        suite("org.junit.platform:junit-platform-launcher")
        suite("org.junit.jupiter:junit-jupiter")
        suite(project(":ledger-domain"))
        suite(project(":ledger-application"))
        suite(project(":ledger-attestation"))
        // The shared architecture and source rules (package org.veridger.testing) of the test platform.
        suite(project(":ledger-test-platform"))
        suite(testFixtures(project(":ledger-files")))
    }
    repositoryScanTestImplementation(libs.archunit)
    // The contract vectors that every producer of a manifest shares are read as JSON.
    testImplementation("tools.jackson.core:jackson-databind")
}

// The shared contract vectors of the manifest (adapters/contract) are test resources: the JavaScript and pytest adapters read
// the same file from the repository.
sourceSets.named("test") {
    resources.srcDir(rootProject.layout.projectDirectory.dir("adapters/contract"))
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
    // The repository root holds the kind map (veridger-test-kinds.txt) that a producer reads at the project root; the tests
    // that resolve the sources of this module use it as the project root.
    systemProperty("veridger.repo.root", rootProject.layout.projectDirectory.asFile.absolutePath)
}

tasks.named<Test>("repositoryScanTest") {
    systemProperty("veridger.repo.root", rootProject.layout.projectDirectory.asFile.absolutePath)
    systemProperty("veridger.adapter.classes", sourceSets.main.get().java.classesDirectory.get().asFile.absolutePath)
    inputs.files(rootProject.fileTree(rootProject.layout.projectDirectory) {
        include("adapters/**", "build.gradle.kts", "docs/test-adapters.md", "docs/test-adapters.ko.md")
        exclude("**/__pycache__/**", "**/*.pyc", "**/build/**")
    }).withPropertyName("adapterTrees").withPathSensitivity(PathSensitivity.RELATIVE)
}
