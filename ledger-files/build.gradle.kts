// Owner-only file and ACL protection shared by the server (attachments), the CLI (secret store), and the client hook (session keys).
// Keeps POSIX and Windows ACL creation/settlement and LinkOption.NOFOLLOW_LINKS inspection in one module; uses JNA (libs.jna) for Windows SID lookups.
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
    `java-test-fixtures`
}

dependencies {
    implementation(libs.jna)
    // The tests by size (src/test: small, src/processTest: real links of the host, made by cmd.exe where symbolic links are not
    // allowed, src/repositoryScanTest: the architecture and source rules) use the main part of the test platform.
    for (suite in listOf("testImplementation", "processTestImplementation", "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
    }
}

// Tests of the Windows account-name boundary load JNA native code, which Java 25 restricts unless native access is enabled.
// Executable jars declare Enable-Native-Access in their manifest; a test JVM receives the flag explicitly.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
