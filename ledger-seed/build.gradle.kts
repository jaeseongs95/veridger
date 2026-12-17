// The seed bundle: the initial data of a new installation (the default defect categories and the install defaults) in one file
// of the H2 format, written by the build from the text files of ledger-cli (SeedBuilder) and read by ledger-cli (SeedBundle).
// H2 is the format of this one file and nothing else: the ledger database is always an operator-installed DBMS, and
// the product refuses to register H2 as its database; H2 is used solely to package initial seed defaults for migration
// into the target DBMS. That is why the H2 driver is a dependency of this module and
// ledger-attestation, which holds the one SHA-256 helper (Sha256Hex) of the product, and ledger-files (pure JDK with an
// isolated JNA boundary for Windows well-known account SID lookups), which makes the private temporary folder the bundle is
// read from (the permissions of a file are made in ledger-files only).
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
}

dependencies {
    implementation(project(":ledger-attestation"))
    implementation(project(":ledger-files"))
    implementation("com.h2database:h2")

    // The tests by size (src/test: small, src/processTest: a link may need cmd.exe, src/repositoryScanTest: the architecture and
    // source rules) use the main part of the test platform (the rules, the link helper, @VeridgerCase).
    for (suite in listOf("testImplementation", "processTestImplementation", "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
    }
}
