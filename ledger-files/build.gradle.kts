// Owner-only file and ACL protection shared by the server (attachments), the CLI (secret store), and the client hook (session keys).
// Keeps POSIX and Windows ACL creation/settlement and LinkOption.NOFOLLOW_LINKS inspection in one module; uses JNA (libs.jna) for Windows SID lookups.
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
    `java-test-fixtures`
}

dependencies {
    implementation(libs.jna)
    testImplementation(libs.archunit)
    // The shared architecture and source rules (package org.veridger.testing) of the test platform.
    testImplementation(project(":ledger-test-platform"))
    testImplementation(testFixtures(project(":ledger-attestation")))
}

// Tests of the Windows account-name boundary load JNA native code, which Java 25 restricts unless native access is enabled.
// Executable jars declare Enable-Native-Access in their manifest; a test JVM receives the flag explicitly.
tasks.test {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
