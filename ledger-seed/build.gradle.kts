// The seed: the initial data of a new installation (the default issue categories and the installation defaults). Its two text files
// are written in ledger-cli/src/seed and packed into ledger-cli.jar as class path resources; this module reads and checks them
// (SeedBundle, SeedSources) and digests the codes with ledger-attestation, which holds the one SHA-256 helper (Sha256Hex) of the
// product. It needs no database driver and no temporary file.
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
}

dependencies {
    implementation(project(":ledger-attestation"))
    // the one rule of the characters of a text field (VisibleText)
    implementation(project(":ledger-domain"))

    // The tests by size (src/test: small, src/repositoryScanTest: the architecture and source rules) use the main part of the test
    // platform (the rules, @VeridgerCase).
    for (suite in listOf("testImplementation", "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
    }
}
