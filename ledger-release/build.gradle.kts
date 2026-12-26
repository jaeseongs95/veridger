// Release signature verification, checksum manifest validation, semantic versioning, and bounded HTTPS release downloads.
// No Spring; the only product module it uses is ledger-files (the checks of a download target). Shared by the admin web console
// and the command line tool.

plugins {
    id("veridger.mutation-tests")
    id("veridger.java-module")
    `java-test-fixtures`
}

dependencies {
    implementation(project(":ledger-files"))
    // Shared architecture and test annotations (needs no product module).
    testImplementation(project(":ledger-test-platform"))
}

// The pinned download folder uses the native Windows boundary of ledger-files, which Java 25 restricts unless native access is
// enabled; the executable jars declare it in their manifest.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
