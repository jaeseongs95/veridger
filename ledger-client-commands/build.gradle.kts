// The commands of the client side: they run on the computer of the agents and the sources, and reach the server over HTTP only. The
// module depends on no module of the server and on no database, which its architecture test checks.
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
    `java-test-fixtures`
}

dependencies {
    api(project(":ledger-command-line"))
    // Reads and fingerprints keys, and the discovery of the server's address (JDK only, shared with the hook and the server).
    implementation(project(":ledger-attestation"))
    // Release versions (SemVer), which the answers of a server are compared with.
    implementation(project(":ledger-release"))
    // The files of tests as the server reads them (a manifest, JUnit XML).
    implementation(project(":ledger-test-format"))
    // The rules of a manifest (kinds, numbers, names) that the JUnit adapter, the static scanner and the other adapters share.
    implementation(project(":ledger-test-adapter"))
    // The MCP Java SDK client of mcp-check (the SDK the server runs on) and the Jackson 3 mapper it writes JSON with (Boot BOM).
    implementation(libs.mcp.sdk)
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.springframework.boot:spring-boot-jackson")
    // Standard OAuth authorization-code/refresh grant clients; versions follow the Spring Boot BOM.
    implementation("org.springframework.security:spring-security-oauth2-client")

    // The tests by size: src/test (small: the transfer clients and the scanners on plain values and temporary folders),
    // src/integrationTest (the commands on the application, against a loopback HTTP server and an MCP server in an embedded Tomcat),
    // src/processTest (the scripts of the JS and Python adapters with the runtimes of their languages) and src/repositoryScanTest
    // (the architecture and source rules).
    for (suite in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
        suite(testFixtures(project(":ledger-command-line")))
        suite(testFixtures(project(":ledger-attestation")))
        suite(testFixtures(project(":ledger-files")))
        suite(testFixtures(project(":ledger-domain")))
        suite("org.springframework.boot:spring-boot-starter-test")
    }
    // The scanner of the Java sources is compared with the discovery and a run of the JUnit adapter, which the test starts.
    testImplementation("org.junit.platform:junit-platform-launcher")
    // The program of the client side as the tests start it (CliExtension), and the test MCP server of mcp-check: the MCP Java SDK server
    // over Streamable HTTP in an embedded Tomcat. Only a test JVM has it. Boot excludes tomcat-annotations-api and uses the Jakarta
    // annotations API instead; so does this.
    integrationTestImplementation(testFixtures(project(path)))
    testFixturesApi(testFixtures(project(":ledger-command-line")))
    testFixturesImplementation(project(":ledger-attestation"))
    testFixturesImplementation(libs.mcp.sdk)
    testFixturesImplementation("org.apache.tomcat.embed:tomcat-embed-core") {
        exclude(group = "org.apache.tomcat", module = "tomcat-annotations-api")
    }
    testFixturesImplementation("jakarta.annotation:jakarta.annotation-api")
    repositoryScanTestImplementation(libs.archunit)
}

// The scripts of the JS and Python adapters that tests-scan and tests-migrate run with the runtimes of their languages
// (LanguageDiscovery).
tasks.processResources {
    from(rootProject.layout.projectDirectory.dir("adapters")) {
        include("js/veridger-js-discover.js", "js/veridger-js-migrate.js", "js/veridger-manifest.js", "js/veridger-sdk.js")
        include("pytest/veridger_discover.py", "pytest/veridger_migrate.py", "pytest/veridger_pytest.py", "pytest/veridger_sdk.py")
        into("org/veridger/client/tests/discover")
    }
}

// The helpers of the small tests are used by the other suites too.
for (suite in listOf("integrationTest", "processTest", "repositoryScanTest")) {
    sourceSets.named(suite) {
        compileClasspath += sourceSets.test.get().output
        runtimeClasspath += sourceSets.test.get().output
    }
}

// The shared contract vectors of the test manifest (adapters/contract), which tests-scan is held to as every other producer: the
// small tests read them for the Java scanner and the cleaning of a case, the process tests for the discoverers of JS and Python.
sourceSets.test {
    resources.srcDir(rootProject.layout.projectDirectory.dir("adapters/contract"))
}

// Tests of effective Windows service account rights and well-known account SIDs call the Windows API via JNA, which Java 25 restricts
// unless native access is enabled; the executable jar allows it via manifest, while a test JVM receives the flag.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
