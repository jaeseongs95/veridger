// The wire format of the author attestation and the Ed25519 primitives behind it. JDK only (no dependency at all):
// the client hook signs with it and the server verifies with it, so the two sides cannot drift apart.

plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
    // The contract vectors (src/testFixtures/resources/contract) that the hook and the server both test against:
    // the author format and the tool names are defined in each of the two programs, so one set of vectors keeps them equal.
    // The shared architecture and source rules (package org.veridger.testing) are in the main part of ledger-test-platform,
    // which needs no module of the product, so the tests of this module (at the bottom of the modules) can use them too.
    `java-test-fixtures`
}

dependencies {
    // The shared architecture and source rules (package org.veridger.testing) of the test platform.
    testImplementation(project(":ledger-test-platform"))
    // ArchUnit 1.5.1: not in the Boot BOM, see gradle/libs.versions.toml
    testImplementation(libs.archunit)
}

// The version of the build as a resource of this module (org/veridger/attestation/product-version.properties): every program
// that talks to another one (the hook, ledger-cli, the server) depends on this module, so all of them read their own version
// from one place and compare major versions with one rule (ProductVersion).
val productVersion = project.version.toString()
val generateProductVersion = tasks.register<WriteProperties>("generateProductVersion") {
    destinationFile.set(layout.buildDirectory.file("generated/product-version/org/veridger/attestation/product-version.properties"))
    property("version", productVersion)
}

tasks.processResources {
    from(generateProductVersion) {
        into("org/veridger/attestation")
    }
}

tasks.test {
    // the version the build writes into the resource, so a test compares what ProductVersion.current reads with it
    systemProperty("ledger.test.project-version", productVersion)
}
