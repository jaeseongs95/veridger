// File-only JUnit 5 / JUnit Platform test client adapter: writes Veridger test manifest v2 (NDJSON) and result files
// with zero network calls and zero runtime dependencies outside the user's test classpath.
// It is built for Java 25, as every module of the repository is.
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
    // src/processTest starts JVMs of its own whose JUnit Platform launcher finds the listener through the service loader, and
    // runs the Maven wrappers on outputs that are links.
    processTestImplementation("org.junit.platform:junit-platform-launcher")
    processTestImplementation(project(":ledger-test-platform"))
    // The contract vectors that every producer of a manifest shares are read as JSON.
    testImplementation("tools.jackson.core:jackson-databind")
}

// The shared contract vectors of the manifest (adapters/contract) are test resources: the JavaScript and pytest adapters read
// the same file from the repository.
sourceSets.named("test") {
    resources.srcDir(rootProject.layout.projectDirectory.dir("adapters/contract"))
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
    inputs.files(rootProject.fileTree(rootProject.layout.projectDirectory) {
        include("adapters/**", "build.gradle.kts", "docs/test-adapters.md", "docs/test-adapters.ko.md")
        exclude("**/__pycache__/**", "**/*.pyc", "**/build/**")
    }).withPropertyName("adapterTrees").withPathSensitivity(PathSensitivity.RELATIVE)
}

// src/processTest runs the Gradle scripts of the adapter (adapters/gradle) in a real Gradle build of a fixture project: a child
// process of the Gradle installation of this build, offline, with the packaged adapter and the JUnit jars of the test JVM. It
// also runs the Maven wrappers (adapters/maven) with a stand-in for Maven. The scripts under test are inputs.
tasks.named<Test>("processTest") {
    useJUnitPlatform {
        excludeTags("veridger-fixture")
    }
    val adapterJar = tasks.jar.flatMap { it.archiveFile }
    inputs.file(adapterJar).withPropertyName("adapterJar").withPathSensitivity(PathSensitivity.NONE)
    inputs.files(rootProject.layout.projectDirectory.dir("adapters/gradle")).withPropertyName("gradleScripts")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(rootProject.layout.projectDirectory.dir("adapters/maven")).withPropertyName("mavenWrappers")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    val gradleHome = gradle.gradleHomeDir!!.absolutePath
    val repositoryRoot = rootProject.layout.projectDirectory.asFile.absolutePath
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dveridger.adapter.jar=" + adapterJar.get().asFile.absolutePath, "-Dveridger.gradle.home=$gradleHome",
            "-Dveridger.repo.root=$repositoryRoot")
    })
}
