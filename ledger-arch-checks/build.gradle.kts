plugins {
    id("veridger.java-module")
}

dependencies {
    testImplementation(project(":ledger-domain"))
    testImplementation(project(":ledger-attestation"))
    testImplementation(project(":ledger-files"))
    testImplementation(project(":ledger-release"))
    testImplementation(project(":ledger-web"))
    testImplementation(project(":ledger-test-format"))
    testImplementation(project(":ledger-database"))
    testImplementation(project(":ledger-application"))
    testImplementation(project(":ledger-mcp-server"))
    testImplementation(project(":ledger-admin-web"))
    testImplementation(project(":ledger-command-line"))
    testImplementation(project(":ledger-client-commands"))
    testImplementation(project(":ledger-server-tool"))
    testImplementation(project(":ledger-cli"))
    testImplementation(project(":ledger-seed"))
    testImplementation(project(":ledger-hook-client"))
    testImplementation(project(":ledger-client-resident"))
    testImplementation(project(":ledger-test-adapter"))

    // The shared architecture and source rules (package org.veridger.testing) of the test platform.
    testImplementation(project(":ledger-test-platform"))
    testImplementation(testFixtures(project(":ledger-attestation")))
    testImplementation(libs.archunit)
    testImplementation("org.springframework.boot:spring-boot-starter")
}

// The rules of this module read text files of the whole repository (every module, the adapters, the clients, the workflows, the
// scripts, the Dockerfile), so every file is an input but the folders that a tool or a build makes. The list is the one the scans
// skip (SKIPPED_DIRECTORIES of SuppressionRulesTest); a test compares the two.
tasks.named<Test>("test") {
    inputs.files(fileTree(rootDir) {
        exclude(
            "**/.git/**",
            "**/.gradle/**",
            "**/.idea/**",
            "**/.kotlin/**",
            "**/.venv/**",
            "**/__pycache__/**",
            "**/build/**",
            "**/node_modules/**",
            "**/out/**",
        )
    }).withPropertyName("repoWideArchInputs").withPathSensitivity(PathSensitivity.RELATIVE)
}

// TestSpringRulesTest reads the compiled classes of every source set of every module, so they are compiled first. A source set is a
// folder src/<name>/java, and its compile task is named after it.
// The modules are found by their folders, so that this script reads no other project.
val compiledSets = rootDir.listFiles().orEmpty()
    .filter { it.name.startsWith("ledger-") && it.resolve("build.gradle.kts").isFile }.sorted()
    .flatMap { module -> module.resolve("src").listFiles().orEmpty().filter { it.resolve("java").isDirectory }.sorted().map { module to it.name } }

tasks.named<Test>("test") {
    compiledSets.forEach { (module, set) ->
        val compile = if (set == "main") "compileJava" else "compile${set.replaceFirstChar(Char::uppercase)}Java"
        dependsOn(":${module.name}:$compile")
        inputs.files(module.resolve("build/classes/java/$set"))
            .withPropertyName("classes of ${module.name} $set").withPathSensitivity(PathSensitivity.RELATIVE)
    }
    // the classes of all modules with their test code are read into one model
    maxHeapSize = "4g"
}
