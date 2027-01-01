plugins {
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
    id("veridger.mutation-tests")
    `java-test-fixtures`
}

dependencies {
    api(project(":ledger-domain"))
    // The modes of the temporary files of the driver (owner only) and of the registration file: what depends on the kind of the file
    // system is decided in this one module, shared with the server, the command line tool and the hook.
    implementation(project(":ledger-files"))
    // The parser of the settings files, whose failures name the place (SettingsFileLoader); version from the Boot BOM.
    implementation("org.yaml:snakeyaml")
    // Spring JDBC, Spring Data JDBC and Hikari. No JDBC driver: the driver is registered by the user at run time.
    api("org.springframework.boot:spring-boot-starter-data-jdbc")
    // DatabaseDriver names the product of a JDBC URL or of a connection (SqlBuilder); the starter above brings the module, it
    // is named here because the code uses its class directly (version from the Boot BOM)
    implementation("org.springframework.boot:spring-boot-jdbc")
    // Bean Validation for the @Validated settings records: a bad value stops the startup (version from the Boot BOM)
    api("org.springframework.boot:spring-boot-starter-validation")
    // YAML reader and writer (Jackson 3, Boot BOM) of the driver registration file that the admin web and the CLI write.
    api("tools.jackson.dataformat:jackson-dataformat-yaml")

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the driver loader and registrar on fake drivers, the SQL splitter and the probes of plain values, without
    //    the database and without Spring;
    //  - src/integrationTest: the repositories, the migration and the driver on the test PostgreSQL instance, in databases copied from
    //    the migrated template of the test platform (its feature "database");
    //  - src/processTest: the zone of a child JVM;
    //  - src/repositoryScanTest: the architecture rules and the rules of the SQL text of the schema files and the sources.
    for (suite in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
    }
    testImplementation(testFixtures(project(":ledger-domain")))
    testImplementation(testFixtures(project(":ledger-files")))
    // Mockito for the fakes of the JDBC interfaces (a connection, a driver) in the tests of the driver code; the starter brings it
    // with the versions of the Boot BOM
    testImplementation("org.springframework.boot:spring-boot-starter-test")

    integrationTestImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    integrationTestImplementation(testFixtures(project(":ledger-database")))
    integrationTestImplementation(testFixtures(project(":ledger-domain")))
    integrationTestImplementation(testFixtures(project(":ledger-files")))
    integrationTestImplementation("org.springframework.boot:spring-boot-starter-test")
    // The test slices of Spring Boot 4 are modules of their own (version from the Boot BOM): @JdbcTest and @DataJdbcTest
    // for the repository tests, on a database copied from the template (see the test fixtures below).
    integrationTestImplementation("org.springframework.boot:spring-boot-starter-jdbc-test")
    integrationTestImplementation("org.springframework.boot:spring-boot-starter-data-jdbc-test")
    // The JsonMapper of Spring Boot, which the applications bring themselves
    integrationTestImplementation("org.springframework.boot:spring-boot-starter-jackson")
    // JSON test data is written as records and serialized with Jackson 3 (Boot BOM)
    integrationTestImplementation("tools.jackson.core:jackson-databind")
}

// The test database support: the settings, the connection pools and the schema per test on the local PostgreSQL instance,
// the test PC, shared by the tests of the modules that use the database. H2 is not a test database. The PostgreSQL driver is a
// test fixture dependency and so is on the test class path of every module that uses the fixtures; the product ships none, and
// the runtime class path check does not look at test fixtures.
dependencies {
    testFixturesImplementation(platform(libs.spring.boot.bom))
    testFixturesApi("org.postgresql:postgresql")
    // OwnerOnlyFiles: the copy of the driver jar that a test registers (the product refuses a jar that others can write)
    testFixturesImplementation(testFixtures(project(":ledger-domain")))
    testFixturesImplementation("org.springframework:spring-jdbc")
    // the schema services of a test are assembled by the container of the test platform (SchemaServices)
    testFixturesImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    testFixturesImplementation("org.awaitility:awaitility")
    testFixturesImplementation("tools.jackson.core:jackson-databind")
}

// The fake drivers and the driver loaders of the small tests are used by the integration tests of the driver as well.
sourceSets.named("integrationTest") {
    compileClasspath += sourceSets.test.get().output
    runtimeClasspath += sourceSets.test.get().output
}

// the file protection of ledger-files looks up Windows accounts through its native boundary
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

// the documented table of the indexes is compared with the schema files
tasks.named<Test>("repositoryScanTest") {
    inputs.files(fileTree("../docs") { include("database-indexes*.md") })
        .withPropertyName("indexDocuments").withPathSensitivity(PathSensitivity.RELATIVE)
}

// The mutations are made in the logic of the driver, the schema migration, the JDBC configuration and the time conversion; the
// repositories are mostly SQL text, which the integration tests prove against the database and a mutation of Java code does not
// reach. PIT is set up only when a pitest task is asked for.
pluginManager.withPlugin("info.solidsoft.pitest") {
    configure<info.solidsoft.gradle.pitest.PitestPluginExtension> {
        targetClasses.set(setOf("org.veridger.database.driver.*", "org.veridger.database.schema.*", "org.veridger.database.jdbc.*",
            "org.veridger.database.time.*"))
    }
}
