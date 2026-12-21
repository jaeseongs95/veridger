// Release signature verification, checksum manifest validation, semantic versioning, and bounded HTTPS release downloads.
// JDK only (no Spring or external runtime dependency), shared by the admin web console and the command line tool.

plugins {
    id("veridger.java-module")
    `java-test-fixtures`
}

dependencies {
    // Shared architecture and test annotations (needs no product module).
    testImplementation(project(":ledger-test-platform"))
}
