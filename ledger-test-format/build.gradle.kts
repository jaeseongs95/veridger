// The files of tests: the reader and the writer of a test manifest, the reader of JUnit XML, and the limits of both. The server reads
// an uploaded file with them, and the command line of a client PC writes and checks a file with them before it sends it, so both
// read a file the same way. It holds no database, no Spring and nothing of the server.
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
}

dependencies {
    // the case numbers, the outcomes and the rules of the texts, which are part of the records
    api(project(":ledger-domain"))
    implementation("tools.jackson.core:jackson-core")

    // The tests by size (src/test: small, src/repositoryScanTest: the architecture and source rules).
    for (suite in listOf("testImplementation", "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
    }
    // the contract vectors are read as JSON
    testImplementation("tools.jackson.core:jackson-databind")
    repositoryScanTestImplementation(libs.archunit)
}

// The shared contract vectors of the test manifest (adapters/contract), which every producer and this reader are held to.
sourceSets.named("test") {
    resources.srcDir(rootProject.layout.projectDirectory.dir("adapters/contract"))
}
