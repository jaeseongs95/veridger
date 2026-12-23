plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
    `java-test-fixtures`
}

dependencies {
    // Spring Data mapping annotations (@Table, @Id, @Version, @CreatedBy ...) are allowed on the aggregates; no web, no Jackson.
    api("org.springframework.data:spring-data-relational")
    // The constraints of the records that are stored (Jakarta Validation, the API only; version from the Boot BOM). They are run where
    // the values are written: the validator belongs to ledger-database.
    api("jakarta.validation:jakarta.validation-api")

    // The one SHA-256 helper of the product (Sha256Hex). ledger-attestation is JDK-only, so the domain stays free of web and Jackson.
    implementation(project(":ledger-attestation"))

    testFixturesImplementation(platform(libs.spring.boot.bom))
    // These fixtures keep what needs a domain class (TestOwners, OwnerOnlyFiles) and hand on the other attestation fixtures
    // and the shared rules of the test platform.
    testFixturesApi(testFixtures(project(":ledger-attestation")))
    testFixturesApi(project(":ledger-test-platform"))
    testFixturesApi("org.assertj:assertj-core")
    testFixturesApi("org.junit.jupiter:junit-jupiter")

    // The tests by size (src/test: small, src/repositoryScanTest: the architecture and source rules and their controls) use the
    // main part of the test platform (the rules, ArchUnit, @VeridgerCase).
    for (suite in listOf("testImplementation", "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
    }
    // runs the constraints of the records in their tests; version from the Boot BOM
    testImplementation("org.hibernate.validator:hibernate-validator")
}
