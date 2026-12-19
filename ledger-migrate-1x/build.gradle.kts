// The tool that moves a 1.x installation to 2.0: stop-1x, import-secrets-1x, import-1x and
// retire-1x. A Spring Boot application with its own main on the same JVM, shipped as its own jar next to the other jars. It reads
// the 1.x ledger and writes through the repositories of the 2.0 modules below; none of the 2.0 modules depends on it, and none
// of the jars of the 2.0 services holds a class of it.

plugins {
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
    // Spring Boot Gradle plugin: bootJar builds the one executable jar (java -jar ledger-migrate-1x.jar); version managed at the root.
    id("org.springframework.boot")
}

dependencies {
    // Spring Boot core, logging, MessageSource. The database beans exist only for a command that uses the database and only when a
    // JDBC driver is registered (the same arrangement as ledger-cli): the product ships no driver, the operator registers one.
    implementation("org.springframework.boot:spring-boot-starter")
    // The ledger repositories and services of 2.0 (with the database module: Spring Data JDBC, Hikari, no JDBC driver; and the
    // domain). The import writes through them.
    implementation(project(":ledger-application"))
    // Bean Validation for the @Validated settings record of the 1.x source: a bad value stops the startup (version from the Boot BOM)
    implementation("org.springframework.boot:spring-boot-starter-validation")
    // The command line machinery (runner, refusals and their report, texts, output) and the secret store of ledger-cli: the tool runs on
    // them and copies none of them, so its secret store is the one the 2.0 services read and cannot drift. Only the classes of that
    // module (its plain jar) are taken, none of its libraries (H2, the MCP client): the tool needs none of them.
    implementation(project(":ledger-cli")) {
        isTransitive = false
    }
    // The reader of the seed, for the instance name that the post-processor of ledger-cli takes from it (the seed resources come in the
    // plain jar of ledger-cli).
    implementation(project(":ledger-seed"))

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the row mappers, the plans and the messages on plain values, mocks and temporary folders, and the
    //    scripted boundaries (input, output, service manager) the other suites share;
    //  - src/integrationTest: the real tool (ToolExtension) and the services of the application module on the test PostgreSQL:
    //    the 2.0 ledger copied from the migrated template, the 1.x ledger a schema of its own;
    //  - src/processTest: the help of the jar's entry point and the service manager, which start Java processes;
    //  - src/repositoryScanTest: the architecture rules and the layout of the repository.
    for (testConfiguration in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        testConfiguration("org.springframework.boot:spring-boot-starter-test")
        // The shared architecture and source rules (package org.veridger.testing) of the test platform.
        testConfiguration(project(":ledger-test-platform"))
        // The child JVM fixtures.
        testConfiguration(testFixtures(project(":ledger-attestation")))
        // OwnerOnlyFiles (owner-only file rights) needs a domain class, so it stays in the domain test fixtures.
        testConfiguration(testFixtures(project(":ledger-domain")))
        // JSON test data is read with Jackson 3 (Boot BOM)
        testConfiguration("tools.jackson.core:jackson-databind")
    }
    // The databases of the test platform: a copy of the migrated template per test.
    integrationTestImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    // The test database support (the PostgreSQL of the test PC: settings, pools, schema per test, PostgreSQL driver), for the 1.x
    // ledger and the empty schemas.
    integrationTestImplementation(testFixtures(project(":ledger-database")))
    // The context of the service tests of the application module (LedgerAppContext, Scenario, the key ring): the import is tested
    // in a context of the real services. The configuration is offered by ledger-application for this purpose.
    integrationTestImplementation(project(path = ":ledger-application", configuration = "testSupport"))
    // ArchUnit 1.5.1: see gradle/libs.versions.toml
    repositoryScanTestImplementation(libs.archunit)
}

tasks.bootJar {
    archiveFileName = "ledger-migrate-1x.jar"
    // On Windows this program resolves well-known account SIDs via JNA in WindowsAccountNames (ledger-files). Java 25
    // restricts native access unless enabled, so the executable jar declares Enable-Native-Access in its manifest (JEP 472)
    // to avoid stderr warnings when launched with `java -jar`.
    manifest {
        attributes("Enable-Native-Access" to "ALL-UNNAMED")
    }
}

// The scripted boundaries of the small tests are used by the other suites too.
for (suite in listOf("integrationTest", "processTest", "repositoryScanTest")) {
    sourceSets.named(suite) {
        compileClasspath += sourceSets.test.get().output
        runtimeClasspath += sourceSets.test.get().output
    }
}

// Tests reach the Windows well-known account SID boundary via JNA, which Java 25 restricts unless native access is enabled; the
// executable jar allows it via manifest, while a test JVM receives the flag explicitly.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

// The source scans of this module read the build scripts and the sources of the other modules as text, and the tool's own check
// without a driver reads the list of commands of the documentation. The root of the repository is passed in, never guessed, and
// the files are inputs, so a change of them runs the tests again.
tasks.withType<Test>().matching { it.name == "repositoryScanTest" || it.name == "integrationTest" }.configureEach {
    systemProperty("ledger.docs.root", rootProject.layout.projectDirectory.asFile.absolutePath)
}
tasks.named<Test>("integrationTest") {
    // The check without a driver reads the sources of ledger-cli and of this tool for the one place that refuses.
    inputs.files(rootProject.fileTree(rootProject.layout.projectDirectory) {
        include("ledger-cli/src/main/java/**/*.java", "ledger-migrate-1x/src/main/java/**/*.java")
    }).withPropertyName("commandSources").withPathSensitivity(PathSensitivity.RELATIVE)
}
tasks.named<Test>("repositoryScanTest") {
    inputs.files(rootProject.fileTree(rootProject.layout.projectDirectory) {
        include("settings.gradle.kts", "ledger-*/build.gradle.kts", "ledger-*/src/main/java/**/*.java")
    }).withPropertyName("repositorySources").withPathSensitivity(PathSensitivity.RELATIVE)
}
