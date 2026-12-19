plugins {
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
}

dependencies {
    api(project(":ledger-database"))
    // The signed author attestation (token format and Ed25519 primitives, JDK only), shared with the client hook.
    implementation(project(":ledger-attestation"))
    // Shared owner-only POSIX/ACL file protection.
    implementation(project(":ledger-files"))
    // Jakarta Validation (Hibernate Validator, Boot BOM): the service input records carry the constraints; the
    // records are public API of this module, so the consumers need the annotations on their compile classpath.
    api("org.springframework.boot:spring-boot-starter-validation")
    // Jackson 3 (Boot BOM): history changes, before_data and receipt responses are records written as JSON text.
    // Spring Boot's starter makes the JsonMapper bean that LedgerJson derives its mappers from.
    implementation("org.springframework.boot:spring-boot-starter-jackson")
    implementation("tools.jackson.core:jackson-databind")
    // Apache HttpClient 5 (Apache-2.0, Boot BOM): the OIDC key loader connects to the very addresses it checked, through a
    // resolver of its own per request, which the HTTP client of the JDK has no place for.
    implementation("org.apache.httpcomponents.client5:httpclient5")

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the attachment store, the file protection, the settings, the codecs and the rules of the services on plain
    //    values and temporary directories, without the database and without Spring;
    //  - src/integrationTest: the services in the Spring Boot application on the test PostgreSQL instance, each context on a database
    //    copied from the migrated template of the test platform (its feature "database"); the upgrade tests migrate a schema of
    //    their own with the test fixtures of ledger-database;
    //  - src/processTest: a cursor read by a second JVM;
    //  - src/repositoryScanTest: the architecture rules and the rules of the sources.
    for (suite in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
    }
    // TestOwners needs a domain class, so it stays in the domain test fixtures.
    testImplementation(testFixtures(project(":ledger-domain")))
    // The contract vectors of the author format and of the tool names, which the client hook tests against as well: the server's
    // side of that contract is tested here (ContractVectorsTest).
    testImplementation(testFixtures(project(":ledger-attestation")))
    testImplementation(testFixtures(project(":ledger-files")))
    // Mockito and the configuration property binder of Spring Boot (the starter brings them with the versions of the Boot BOM)
    testImplementation("org.springframework.boot:spring-boot-starter-test")

    integrationTestImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    integrationTestImplementation(testFixtures(project(":ledger-domain")))
    integrationTestImplementation(testFixtures(project(":ledger-attestation")))
    integrationTestImplementation(testFixtures(project(":ledger-files")))
    // The test database support of ledger-database (TestDatabase, TestSchemaServices, LockWaits, the PostgreSQL driver jar).
    integrationTestImplementation(testFixtures(project(":ledger-database")))
    integrationTestImplementation("org.springframework.boot:spring-boot-starter-test")

    // ArchUnit 1.5.1: not in the Boot BOM, see gradle/libs.versions.toml
    repositoryScanTestImplementation(libs.archunit)
}

// The shared contract vectors of the test manifest (adapters/contract), which every producer and this reader are held to.
sourceSets.named("test") {
    resources.srcDir(rootProject.layout.projectDirectory.dir("adapters/contract"))
}

// The DB-free helpers of the small tests (the store fixture, the upload bodies, the key ring) are used by the integration tests too.
sourceSets.named("integrationTest") {
    compileClasspath += sourceSets.test.get().output
    runtimeClasspath += sourceSets.test.get().output
}

// The test support of this module (the application context of the service tests, the scenario helpers, the key ring) is offered
// to the tests of ledger-migrate-1x, whose import runs in a context of the real services: the compiled classes of the small and the
// integration tests as one jar, consumed through the configuration testSupport only. No main code of any module depends on it.
val testSupportJar = tasks.register<Jar>("testSupportJar") {
    description = "Assembles the compiled small and integration tests of this module as the test support of ledger-migrate-1x."
    archiveClassifier = "test-support"
    from(sourceSets.test.get().output)
    from(sourceSets.named("integrationTest").get().output)
}
val testSupport = configurations.create("testSupport") {
    isCanBeConsumed = true
    isCanBeResolved = false
}
artifacts.add(testSupport.name, testSupportJar)

// Tests reach the Windows well-known account SID boundary via JNA, which Java 25 restricts unless native access is enabled;
// executable jars allow it via manifest attribute, while a test JVM receives the flag explicitly.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
