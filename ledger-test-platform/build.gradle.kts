// The test platform: the support that the tests of every module share (the test database, and later the Spring context catalog and
// the process harnesses). Test code only: no main code of another module depends on it (verifyRuntimeClasspath checks that), and
// it is the one module whose runtime classpath may hold the PostgreSQL JDBC driver, which the tests connect with.
plugins {
    // the integration tests of the platform itself use the test PostgreSQL instance
    id("veridger.database-tests")
}

dependencies {
    // The migrator and the schema files of the product build the template database (Spring JDBC and Hikari come with it).
    api(project(":ledger-database"))
    // The domain value types (the SHA-256 digest of a schema file) that the migrator's API hands out.
    api(project(":ledger-domain"))
    api("org.postgresql:postgresql")
    constraints {
        // the patched driver, as in the tests of the other modules
        api(libs.postgresql)
    }
}
