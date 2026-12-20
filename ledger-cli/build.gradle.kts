
plugins {
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
    // Spring Boot Gradle plugin: bootJar builds the one executable jar (java -jar ledger-cli.jar); version managed at the root.
    id("org.springframework.boot")
}

dependencies {
    // Spring Boot core, logging, MessageSource. The database beans exist only when a JDBC driver is registered (see
    // org.veridger.cli.database), because secret-set and driver-register must run before any JDBC driver exists on this
    // machine; the application excludes DataSourceAutoConfiguration, the DataSource comes from the registered driver.
    implementation("org.springframework.boot:spring-boot-starter")
    // The ledger services (key registration ...) with the database module (Spring Data JDBC, Hikari; no JDBC driver) and the
    // domain: the same modules the admin web uses for its console.
    implementation(project(":ledger-application"))
    // Bean Validation for the @Validated settings records: a bad value stops the startup (version from the Boot BOM)
    implementation("org.springframework.boot:spring-boot-starter-validation")
    // Reads and fingerprints the public key of a session key (JDK only, shared with the hook and the server).
    implementation(project(":ledger-attestation"))
    // Shared owner-only POSIX/ACL file protection, shared with the server and the hook.
    implementation(project(":ledger-files"))
    // The kind map and the manifest rules that the JUnit adapter, the static scanner and the other adapters share.
    implementation(project(":ledger-test-adapter"))
    // The MCP Java SDK client of mcp-check (the SDK the server runs on) and the Jackson 3 mapper it writes JSON with (Boot BOM).
    implementation(libs.mcp.sdk)
    implementation("tools.jackson.core:jackson-databind")
    // Standard OAuth authorization-code/refresh grant clients; versions follow the Spring Boot BOM.
    implementation("org.springframework.security:spring-security-oauth2-client")
    // The reader of the seed (the initial data of a new installation); the two text files of src/seed are packed below as its
    // class path resources.
    implementation(project(":ledger-seed"))

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the commands, the secret store, the deploy files, the transfer clients and the scanners on plain values,
    //    temporary directories and mocks, without the database, a Spring context, a child process or a socket; the readers of the
    //    repository files that the scan and process tests share;
    //  - src/integrationTest: the real command line application (CliExtension) and the light Spring contexts, on the test PostgreSQL
    //    instance (a database copied from the migrated template of the test platform, or an empty schema for the tests of the
    //    migration), and the transfer and OAuth clients against a loopback HTTP server;
    //  - src/processTest: the shipped installer, updater and signature scripts in child processes (cmd.exe, Windows PowerShell, sh) and
    //    the child JVMs; they open no test database;
    //  - src/repositoryScanTest: the architecture rules and the rules of the documents, the workflows and the sources of the repository.
    for (suite in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
        // The child JVM, installer sandbox and contract vector fixtures.
        suite(testFixtures(project(":ledger-attestation")))
        // Shared test fixtures for directory links, host shell probes, and broad-access helpers.
        suite(testFixtures(project(":ledger-files")))
        // OwnerOnlyFiles (owner-only file rights) needs a domain class, so it stays in the domain test fixtures.
        suite(testFixtures(project(":ledger-domain")))
        // Mockito, the output capture and the context runner of Spring Boot (versions of the Boot BOM).
        suite("org.springframework.boot:spring-boot-starter-test")
    }
    integrationTestImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    // The empty schemas of the migration tests, the scan filter of the product's data source and the driver registration.
    integrationTestImplementation(testFixtures(project(":ledger-database")))
    // ArchUnit 1.5.1: see gradle/libs.versions.toml
    repositoryScanTestImplementation(libs.archunit)
}

// The plain jar (the classes of this module with the classifier plain, which the Boot plugin gives it) stays enabled: the migration
// tool (ledger-migrate-1x) is built on the command line machinery and the secret store of this module and takes its classes from
// it, so its secret store cannot differ from this one. It takes no library of this module with it (isTransitive = false there).
tasks.jar {
    enabled = true
}

tasks.bootJar {
    archiveFileName = "ledger-cli.jar"
    // On Windows this program resolves well-known account SIDs via JNA in WindowsAccountNames (ledger-files). Java 25
    // restricts native access unless enabled, so the executable jar declares Enable-Native-Access in its manifest (JEP 472)
    // to avoid stderr warnings when launched with `java -jar`.
    manifest {
        attributes("Enable-Native-Access" to "ALL-UNNAMED")
    }
}

// The seed: the text files of src/seed are packed as they are into the tool, below org/veridger/seed/ (SeedBundle.RESOURCE_DIRECTORY
// of ledger-seed), and read and checked from the class path when they are first asked for. They are the only place the default
// issue categories and the defaults of an installation are written; the instance name reaches the configuration when the program
// starts (HostDefaultsEnvironmentPostProcessor), not through the build, so the resources are copied as they are.
val seedSources = layout.projectDirectory.dir("src/seed")
tasks.processResources {
    from(seedSources) {
        include("issue-categories.tsv", "install-defaults.properties")
        into("org/veridger/seed")
    }
    // The discoverers of the JS and Python adapters, which tests-scan runs with the runtimes of their languages (LanguageDiscovery).
    from(rootProject.layout.projectDirectory.dir("adapters")) {
        include("js/veridger-js-discover.js", "js/veridger-manifest.js", "js/veridger-sdk.js")
        include("pytest/veridger_discover.py", "pytest/veridger_pytest.py", "pytest/veridger_sdk.py")
        into("org/veridger/cli/tests/discover")
    }
}

// The DB-free helpers of the small tests (the recording output, the stored secrets, the readers of the repository files) are used by
// the other suites too.
for (suite in listOf("integrationTest", "processTest", "repositoryScanTest")) {
    sourceSets.named(suite) {
        compileClasspath += sourceSets.test.get().output
        runtimeClasspath += sourceSets.test.get().output
    }
}

// Tests of effective Windows service account rights and well-known account SIDs call the Windows API via JNA, which Java 25 restricts
// unless native access is enabled; the executable jar allows it via manifest, while a test JVM receives the flag.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

// The tests that read the repository (the READMEs, the release notes, the workflows, the installer scripts and the sources of the
// other modules) get its root passed in, never guessed, and the files are inputs, so a change of a document or of the code a
// document mirrors runs them again. The host update test starts the built command line jar.
val hostUpdateCliJar = tasks.bootJar.flatMap { it.archiveFile }
tasks.withType<Test>().matching { it.name != "test" }.configureEach {
    systemProperty("ledger.docs.root", rootProject.layout.projectDirectory.asFile.absolutePath)
    inputs.files(rootProject.fileTree(rootProject.layout.projectDirectory) {
        include("README*.md", "docs/**/*.md", "clients/**", "settings.gradle.kts", "build.gradle.kts",
            "ledger-*/src/main/java/**/*.java", "ledger-cli/src/seed/**", "ledger-database/src/main/resources/**",
            "deploy/*", "ledger-*/build.gradle.kts", "ledger-*/src/test*/java/**/*.java", "ledger-*/src/*Test/java/**/*.java",
            "bin/**", "web/**", "mcp/**", "sql/**", "tests/**", ".github/**", "gradle/**", "gradlew*", "adapters/**")
    }).withPropertyName("documentationSources").withPathSensitivity(PathSensitivity.RELATIVE)
}
tasks.named<Test>("integrationTest") {
    inputs.file(hostUpdateCliJar).withPropertyName("hostUpdateCliJar")
    systemProperty("ledger.test.cli-jar", hostUpdateCliJar.get().asFile.absolutePath)
}

// The process tests spend their time waiting for the installers, updaters and child JVMs they start, and a few classes take minutes
// while most take seconds. Gradle hands the classes to its test JVMs in turn when the task starts, so with several JVMs the long
// classes can pile up in one of them while the others are idle. Instead the classes run at the same time inside one test JVM, taken
// from one queue by four threads; the methods of a class run one after the other. Each test works in a temporary folder of its own
// and the classes share no state that changes.
tasks.named<Test>("processTest") {
    maxParallelForks = 1
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "same_thread")
    systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", "4")
}

// mcp-check is tested against an MCP server started in the test: the MCP Java SDK server over Streamable HTTP in an embedded
// Tomcat. Tomcat brings the servlet classes, and the tests of the CLI itself assert that the CLI has none, so these
// tests have a source set and a test task of their own: it sees what the tests see (the test classes and their dependencies)
// and adds Tomcat. Boot excludes tomcat-annotations-api and uses the Jakarta annotations API instead; so does this.
// The tests of the command line application itself assert that it has no servlet classes (CLI-002), which is why these tests have a
// source set and a test task of their own: they see what the integration tests see (the command line harness and its dependencies)
// and add Tomcat. They open no test database. Boot excludes tomcat-annotations-api and uses the Jakarta annotations API instead; so
// does this.
val integrationTestSet: SourceSet = sourceSets.getByName("integrationTest")
val serverTest: SourceSet = sourceSets.create("serverTest") {
    compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output + integrationTestSet.output +
        configurations.getByName("integrationTestCompileClasspath")
    runtimeClasspath += output + compileClasspath + configurations.getByName("integrationTestRuntimeClasspath")
}
configurations["serverTestImplementation"].extendsFrom(configurations.getByName("integrationTestImplementation"))
configurations["serverTestRuntimeOnly"].extendsFrom(configurations.getByName("integrationTestRuntimeOnly"))
dependencies {
    "serverTestImplementation"("org.apache.tomcat.embed:tomcat-embed-core") {
        exclude(group = "org.apache.tomcat", module = "tomcat-annotations-api")
    }
    "serverTestImplementation"("jakarta.annotation:jakarta.annotation-api")
}
val serverTestTask = tasks.register<Test>("serverTest") {
    description = "Runs the tests that need an MCP server (embedded Tomcat)."
    group = "verification"
    testClassesDirs = serverTest.output.classesDirs
    classpath = serverTest.runtimeClasspath
    shouldRunAfter(tasks.test)
}
tasks.named("check") { dependsOn(serverTestTask) }
