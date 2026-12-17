plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
    `java-test-fixtures`
}

dependencies {
    // Spring Data mapping annotations (@Table, @Id, @Version, @CreatedBy ...) are allowed on the aggregates; no web, no Jackson.
    api("org.springframework.data:spring-data-relational")

    // The one SHA-256 helper of the product (Sha256Hex). ledger-attestation is JDK-only, so the domain stays free of web and Jackson.
    implementation(project(":ledger-attestation"))

    testFixturesImplementation(platform(libs.spring.boot.bom))
    // These fixtures keep what needs a domain class (TestOwners, OwnerOnlyFiles) and hand on the other attestation fixtures
    // and the shared rules of the test platform.
    testFixturesApi(testFixtures(project(":ledger-attestation")))
    testFixturesApi(project(":ledger-test-platform"))
    testFixturesApi("org.assertj:assertj-core")
    testFixturesApi("org.junit.jupiter:junit-jupiter")

    // The shared architecture and source rules (package org.veridger.testing) of the test platform.
    testImplementation(project(":ledger-test-platform"))
    // ArchUnit 1.5.1: see gradle/libs.versions.toml
    testImplementation(libs.archunit)
}
