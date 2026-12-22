plugins {
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
    // Spring Boot Gradle plugin: bootJar builds the one executable jar (java -jar ledger-admin-web.jar); version managed at the root.
    id("org.springframework.boot")
}

dependencies {
    // The ledger services (projects, grants, common codes, read services) with the database module and the domain.
    implementation(project(":ledger-application"))
    // The request body limit filter shared with the MCP server (RequestSizeFilter extends it).
    implementation(project(":ledger-web"))
    // Release signature/checksum verification and SemVer (JDK only, shared with ledger-cli).
    implementation(project(":ledger-release"))
    // The update queue writes the staged files through the pinned directory of this module.
    implementation(project(":ledger-files"))
    // Spring MVC with server-side rendering by Thymeleaf; the CSRF token is added to th:action forms by Spring Security.
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
    // Login, session, CSRF, Host allow list (firewall) and the security headers in one Spring Security chain.
    implementation("org.springframework.boot:spring-boot-starter-security")
    // The bearer token filter of Spring Security (BearerTokenAuthenticationFilter and its token resolver) reads the admin token of API clients; no JWT is used.
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    // OIDC oauth2Login: the provider is configuration (spring.security.oauth2.client.*), no provider is named in code.
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
    // Passkeys: the WebAuthn support of Spring Security (sign-in, registration, the check of every approval; WebAuthn4J is its
    // engine, Apache-2.0) and the one-time token sign-in that carries the code of the owner's shell are in spring-security-core/web.
    implementation(libs.spring.security.webauthn)
    // RestClient (with its builder auto-configuration) for the MCP health check of the overview.
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    // /healthz is the Actuator health endpoint.
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-jackson")
    implementation("tools.jackson.core:jackson-databind")
    // YAML writer of the driver registration file (the same Jackson 3 mapper family, version from the Boot BOM).
    implementation("tools.jackson.dataformat:jackson-dataformat-yaml")
    // Safe server-side CommonMark/GFM renderer (BSD-2-Clause, zero transitive dependencies); escapes raw HTML and enforces CSP.
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commonmark.ext.gfm.strikethrough)
    implementation(libs.commonmark.ext.task.list.items)

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the presenters, the security helpers, the request size filter, the update client and the signature checks
    //    on plain values and mocks, without the database, a Spring context, a browser or a socket; the headless browser launcher that
    //    the process and integration tests share;
    //  - src/integrationTest: the real application in a Spring Boot context (MockMvc or a real server on a random port) on the test
    //    PostgreSQL instance, each context on a database copied from the migrated template of the test platform (its feature
    //    "database"), the pages in a headless browser, and the light Spring contexts;
    //  - src/processTest: the headless browser launcher itself and a page script, with no database;
    //  - src/repositoryScanTest: the architecture rules and the rules of the templates, the style sheets and the scripts.
    for (suite in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
        // TestOwners and OwnerOnlyFiles (they need a domain class) stay in the domain test fixtures.
        suite(testFixtures(project(":ledger-attestation")))
        suite(testFixtures(project(":ledger-files")))
        suite(testFixtures(project(":ledger-release")))
        suite(testFixtures(project(":ledger-domain")))
        // The tests play the client hook of an author: they make an Ed25519 key pair and sign as the hook does (JDK only).
        suite(project(":ledger-attestation"))
        suite("org.springframework.boot:spring-boot-starter-test")
    }
    integrationTestImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    // MockMvc and @AutoConfigureMockMvc (Boot 4 keeps the MVC test support in its own starter).
    integrationTestImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    // Spring Security test support: the security filter chain in MockMvc.
    integrationTestImplementation("org.springframework.boot:spring-boot-starter-security-test")
    // The scan filter of the product's data source, the driver registration and the archived attachments of the old layout.
    integrationTestImplementation(testFixtures(project(":ledger-database")))
    // ArchUnit 1.5.1: not in the Boot BOM, see gradle/libs.versions.toml
    repositoryScanTestImplementation(libs.archunit)
}

// The DB-free helpers of the small tests (the headless browser launcher, the signatures of the update) are used by the other suites.
for (suite in listOf("integrationTest", "processTest", "repositoryScanTest")) {
    sourceSets.named(suite) {
        compileClasspath += sourceSets.test.get().output
        runtimeClasspath += sourceSets.test.get().output
    }
}

tasks.withType<Test>().configureEach {
    // Tests reach the Windows well-known account SID boundary via JNA, which Java 25 restricts unless native access is
    // enabled; the executable jar allows it with its manifest, while a test JVM receives the flag explicitly.
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("ledger.test.project-version", project.version.toString())
}

tasks.named<Test>("integrationTest") {
    // Cap Spring's LRU test context cache so one-off security/setup contexts are closed and GC'd promptly instead of
    // retaining 32 full Spring Boot + Tomcat contexts in heap across the suite.
    jvmArgs("-Dspring.test.context.cache.maxSize=10")
    // The Host allow list tests send a Host header that differs from the address they connect to.
    jvmArgs("-Djdk.httpclient.allowRestrictedHeaders=host")
}

// The screenshots of the README (docs/development.md, "README screenshots"): a source set of its own that sees what the tests
// see (the integration test support: the test database, the clock, the signing hook, the headless browser). Its one class is run only by
// readmeScreenshots, never by test or check; check compiles it, so that it keeps building with the code it shows.
val integrationTestSet: SourceSet = sourceSets.getByName("integrationTest")
val screenshots: SourceSet = sourceSets.create("screenshots") {
    compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output + integrationTestSet.output +
        configurations.getByName("integrationTestCompileClasspath")
    runtimeClasspath += output + compileClasspath + configurations.getByName("integrationTestRuntimeClasspath")
}
configurations["screenshotsImplementation"].extendsFrom(configurations.getByName("integrationTestImplementation"))
configurations["screenshotsRuntimeOnly"].extendsFrom(configurations.getByName("integrationTestRuntimeOnly"))
tasks.register<Test>("readmeScreenshots") {
    description = "Loads the demo ledger into the test database and captures the admin console screenshots of the README."
    group = "documentation"
    testClassesDirs = screenshots.output.classesDirs
    classpath = screenshots.runtimeClasspath
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("ledger.screenshots.directory",
        rootProject.layout.projectDirectory.dir("docs/screenshots").asFile.absolutePath)
    // The capture measures nothing: it adds no coverage data to the reports of the module.
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
}
tasks.named("check") { dependsOn(screenshots.classesTaskName) }

val veridgerVersion = project.version.toString()
springBoot {
    // The admin web reads only the version of the build. A build time would change the file at every build, and with it the
    // classes of the module and every test task that has them on its class path, so an unchanged build would test again.
    buildInfo {
        excludes.set(setOf("time"))
    }
}
val generateVersionProperties = tasks.register<WriteProperties>("generateVersionProperties") {
    description = "Writes the current project version to the generated application.properties resource."
    destinationFile.set(layout.buildDirectory.file("generated/version/application.properties"))
    property("ledger.admin.update.current-version", veridgerVersion)
}

tasks.processResources {
    from(generateVersionProperties)
}

tasks.bootJar {
    archiveFileName = "ledger-admin-web.jar"
    // On Windows this program resolves well-known account SIDs via JNA in WindowsAccountNames (ledger-files). Java 25
    // restricts native access unless enabled, so the executable jar declares Enable-Native-Access in its manifest (JEP 472)
    // to avoid stderr warnings when launched with `java -jar`.
    manifest {
        attributes("Enable-Native-Access" to "ALL-UNNAMED")
    }
}
