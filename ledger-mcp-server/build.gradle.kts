import org.veridger.gradle.ConcurrentClasses
import org.veridger.gradle.JarPathProperty

plugins {
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
    // Spring Boot Gradle plugin: bootJar builds the one executable jar (java -jar ledger-mcp-server.jar); version managed at the root.
    id("org.springframework.boot")
}

// The built client hook (ledger-client-hook.jar, the light client, with the resident program ledger-hook-resident.jar next to it),
// only for the tests: the round trip test signs with the real hook, started as a process, and calls this server with
// what it printed. It is not part of the server, and only the systemTest suite needs it. The hook module puts the two jars into one
// folder and hands them over in its configuration hookRuntime.
val hookRuntime = configurations.register("hookRuntime") { isCanBeConsumed = false }

dependencies {
    hookRuntime(project(path = ":ledger-client-resident", configuration = "hookRuntime"))
    // The services of the ledger (write gate, receipts, history, queries) with the database module and the domain.
    implementation(project(":ledger-application"))
    // The request body limit filter shared with the admin web (RequestSizeFilter extends it).
    implementation(project(":ledger-web"))
    // The digest of the arguments of a call (RFC 8785 canonical form, SHA-256): the tool binding computes it with the
    // class the client hook signs with, so the signed arguments and the received arguments are compared by one rule.
    implementation(project(":ledger-attestation"))
    // Spring AI MCP server over Streamable HTTP on Spring MVC (version from the Spring AI BOM declared at the root).
    implementation("org.springframework.ai:spring-ai-starter-mcp-server-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // Bearer token and Host allow list in one Spring Security filter chain.
    implementation("org.springframework.boot:spring-boot-starter-security")
    // The bearer token filter of Spring Security (BearerTokenAuthenticationFilter and its token resolver); no JWT is used.
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    // The HTTP protocol of the OAuth token, revocation, registration, metadata and key set endpoints.
    implementation(libs.spring.security.oauth2.authorization.server)
    // /healthz is the Actuator health endpoint.
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-jackson")
    implementation("tools.jackson.core:jackson-databind")

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the tool catalog, the descriptions, the inputs and outputs of the tools, the transport, the OAuth and
    //    security boundaries on plain values, without the database, a server or a child process;
    //  - src/integrationTest: the real server in a Spring Boot context on a random port, each context on a database copied from the
    //    migrated template of the test platform (its feature "database");
    //  - src/systemTest: the same server with the built client hook, started as a process (the round trip of a signed call);
    //  - src/repositoryScanTest: the architecture rules, the rules of the sources and the fingerprints of the tool descriptions.
    for (suite in listOf("testImplementation", "integrationTestImplementation", "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
    }
    // The contract vectors live in the attestation test fixtures; TestOwners (it needs a domain class) stays in the domain
    // test fixtures.
    testImplementation(testFixtures(project(":ledger-attestation")))
    testImplementation(testFixtures(project(":ledger-domain")))
    // Mockito and the Spring test support (versions of the Boot BOM).
    testImplementation("org.springframework.boot:spring-boot-starter-test")

    integrationTestImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    // The account of the services, which the maker of the attachment key of a test context is given.
    integrationTestImplementation(project(":ledger-files"))
    // The tests play the client hook (they sign attestations with the shared token format) and start the built hook jar.
    integrationTestImplementation(testFixtures(project(":ledger-attestation")))
    integrationTestImplementation(testFixtures(project(":ledger-domain")))
    // The scan filter that leaves the product's own data source out of a test context (it names a class of ledger-database).
    integrationTestImplementation(testFixtures(project(":ledger-database")))
    integrationTestImplementation("org.springframework.boot:spring-boot-starter-test")

    // ArchUnit 1.5.1: not in the Boot BOM, see gradle/libs.versions.toml
    repositoryScanTestImplementation(libs.archunit)
}

val veridgerVersion = project.version.toString()
val generateVersionProperties = tasks.register<WriteProperties>("generateVersionProperties") {
    description = "Generate application.properties carrying the project version for Spring AI MCP server."
    destinationFile.set(layout.buildDirectory.file("generated/version/application.properties"))
    property("spring.ai.mcp.server.version", veridgerVersion)
}

tasks.processResources {
    from(generateVersionProperties)
}

// The DB-free helpers of the small tests (the tool names, the settings, the failures, the description fingerprints) are used by the
// integration, the scan and the system tests too.
for (suite in listOf("integrationTest", "repositoryScanTest", "systemTest")) {
    sourceSets.named(suite) {
        compileClasspath += sourceSets.test.get().output
        runtimeClasspath += sourceSets.test.get().output
    }
}

// The system tests drive the server with the support classes of the integration tests, so they need the same libraries.
configurations.named("systemTestImplementation") {
    extendsFrom(configurations["integrationTestImplementation"])
}
sourceSets.named("systemTest") {
    compileClasspath += sourceSets["integrationTest"].output
    runtimeClasspath += sourceSets["integrationTest"].output
}

tasks.withType<Test>().configureEach {
    // Tests reach the Windows well-known account SID boundary via JNA, which Java 25 restricts unless native access is
    // enabled; the executable jar allows it with its manifest, while a test JVM receives the flag explicitly.
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("ledger.test.project-version", veridgerVersion)
}

tasks.named<Test>("integrationTest") {
    // The JDK HttpClient refuses to send a Host header unless the property allows it. The Host allow list test
    // must send a Host that differs from the address it connects to.
    jvmArgs("-Djdk.httpclient.allowRestrictedHeaders=host")
    // Most classes share one server and its database, each with a project of its own. That database has four connections.
    ConcurrentClasses.fixed(this, 4)
}

tasks.named<Test>("systemTest") {
    // the path of the hook jar is passed in, never guessed
    jvmArgumentProviders.add(objects.newInstance<JarPathProperty>().apply {
        jars.from(hookRuntime)
        propertyName = "ledger.hook.jar"
        filePrefix = "ledger-client-hook"
    })
}

tasks.register<JavaExec>("inspectToolDescription") {
    group = "verification"
    description = "Print EN/KO descriptions, live I/O contract, and SHA-256 for one MCP tool (-Ptool=<name>)."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.veridger.mcp.ToolDescriptionInspector")
    workingDir = projectDir
    val toolName = providers.gradleProperty("tool")
    argumentProviders.add(CommandLineArgumentProvider {
        val value = toolName.orNull?.trim().orEmpty()
        if (value.isEmpty()) {
            throw GradleException("Pass exactly one tool name with -Ptool=<name> (e.g. -Ptool=ledger_stats).")
        }
        listOf(value)
    })
}

tasks.bootJar {
    archiveFileName = "ledger-mcp-server.jar"
    // On Windows this program resolves well-known account SIDs via JNA in WindowsAccountNames (ledger-files). Java 25
    // restricts native access unless enabled, so the executable jar declares Enable-Native-Access in its manifest (JEP 472)
    // to avoid stderr warnings when launched with `java -jar`.
    manifest {
        attributes("Enable-Native-Access" to "ALL-UNNAMED")
    }
}

// The jar for the system test, which runs the program.
val programJar = configurations.register("programJar") { isCanBeResolved = false }
artifacts.add(programJar.name, tasks.bootJar)
