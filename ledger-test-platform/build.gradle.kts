// The test platform: the support that the tests of every module share. Test code only: no main code of another module depends on it
// (verifyRuntimeClasspath checks that), and it is left out of the coverage and the notices of the product.
//
// Three parts, so that a small test has neither the database nor the browser on its classpath:
//  - the main part (src/main/java): what needs no module of the product but the JDK-only ledger-files, such as the architecture and source rules (package
//    org.veridger.testing) and the cache of the imported classes; every module's tests may use it, even ledger-attestation's,
//    which is at the bottom of the modules;
//  - the feature "database" (src/database/java): the test databases copied from a migrated template. It needs the migrator of
//    ledger-database and the PostgreSQL driver, and is asked for by its capability org.veridger:ledger-test-platform-database
//    (the group, the project name and the feature name) by the integration tests only;
//  - the feature "browser" (src/browser/java): the headless browser that the tests of the admin web and the system test of the
//    installed product drive; its capability is org.veridger:ledger-test-platform-browser.
plugins {
    // the integration tests of the platform itself use the test PostgreSQL instance
    id("veridger.database-tests")
}

val database: SourceSet = sourceSets.create("database")

val browser: SourceSet = sourceSets.create("browser")

java {
    registerFeature("database") {
        usingSourceSet(database)
    }
    registerFeature("browser") {
        usingSourceSet(browser)
    }
}

dependencies {
    // ArchUnit 1.5.1: not in the Boot BOM, see gradle/libs.versions.toml
    api(libs.archunit)
    api("org.junit.jupiter:junit-jupiter-api")
    api("org.assertj:assertj-core")
    // Logs: only the tests of a module that logs use it, and each of those has the logging of its module
    compileOnly(platform(libs.spring.boot.bom))
    compileOnly("ch.qos.logback:logback-classic")
    // ChildProcesses ends the processes of a test the way the product ends its own (ledger-files, JDK only).
    implementation(project(":ledger-files"))
    // @VeridgerCase: the marker of the product's own test adapter that keeps a rewritten test linked to its ledger test case
    // (testRef). Its listener stays dormant unless veridger.manifest.out is set.
    api(project(":ledger-test-adapter"))

    "databaseApi"(platform(libs.spring.boot.bom))
    // The migrator and the schema files of the product build the template database (Spring JDBC and Hikari come with it).
    "databaseApi"(project(":ledger-database"))
    // The domain value types (the SHA-256 digest of a schema file) that the migrator's API hands out.
    "databaseApi"(project(":ledger-domain"))
    "databaseApi"("org.postgresql:postgresql")
    // MockedConnections
    "databaseImplementation"("org.mockito:mockito-core")
    constraints {
        // the patched driver, as in the tests of the other modules
        "databaseApi"(libs.postgresql)
    }

    "browserApi"(platform(libs.spring.boot.bom))
    // The messages of the browser's protocol, which the API hands out.
    "browserApi"("tools.jackson.core:jackson-databind")
    "browserApi"("org.junit.jupiter:junit-jupiter-api")
    // The waits, the end of the browser's process tree, and the folder of a test browser.
    "browserImplementation"(project(":ledger-test-platform"))
    "browserImplementation"(project(":ledger-files"))
    "browserImplementation"("org.springframework:spring-core")

    for (suite in listOf("integrationTestImplementation", "processTestImplementation")) {
        suite(project(":ledger-test-platform")) {
            capabilities {
                requireCapability("org.veridger:ledger-test-platform-browser")
            }
        }
    }
    // the platform's own tests: the small ones of the settings, and the integration tests on the test instance
    for (suite in listOf("testImplementation", "integrationTestImplementation")) {
        suite(project(":ledger-test-platform")) {
            capabilities {
                requireCapability("org.veridger:ledger-test-platform-database")
            }
        }
    }
}
