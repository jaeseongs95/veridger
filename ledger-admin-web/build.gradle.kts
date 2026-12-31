import org.veridger.gradle.ConcurrentClasses
import org.veridger.gradle.VerifyTestCases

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
    // Spring MVC; the pages are React components (frontend/) that get the model of a handler as JSON.
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // The cache of the release check: Spring's Cache abstraction over Caffeine, which expires by a clock (Boot BOM).
    implementation("org.springframework:spring-context-support")
    implementation("com.github.ben-manes.caffeine:caffeine")
    // Login, session, CSRF, Host allow list (firewall) and the security headers in one Spring Security chain.
    implementation("org.springframework.boot:spring-boot-starter-security")
    // The bearer token filter of Spring Security (BearerTokenAuthenticationFilter and its token resolver) reads the admin token of API clients; no JWT is used.
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    // OIDC oauth2Login: the provider is configuration (spring.security.oauth2.client.*), no provider is named in code.
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
    // Passkeys: the WebAuthn support of Spring Security (sign-in, registration, the check of every approval; WebAuthn4J is its
    // engine, Apache-2.0) and the one-time token sign-in that carries the code of the owner's shell are in spring-security-core/web.
    implementation(libs.spring.security.webauthn)
    // RestClient (with its autoconfigured builder) for the MCP health check of the overview.
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    // /healthz is the Actuator health endpoint.
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-jackson")
    implementation("tools.jackson.core:jackson-databind")
    // YAML writer of the driver registration file (the same Jackson 3 mapper family, version from the Boot BOM).
    implementation("tools.jackson.dataformat:jackson-dataformat-yaml")

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the presenters, the security helpers, the request size filter, the update client and the signature checks
    //    on plain values and mocks, without the database, a Spring context, a browser or a socket;
    //  - src/integrationTest: the real application in a Spring Boot context (MockMvc or a real server on a random port) on the test
    //    PostgreSQL instance, each context on a database copied from the migrated template of the test platform (its feature
    //    "database"), the pages in a headless browser, and the light Spring contexts;
    //  - src/repositoryScanTest: the architecture rules and the rules of the pages.
    for (suite in listOf("testImplementation", "integrationTestImplementation", "repositoryScanTestImplementation")) {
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
    // The headless browser of the tests of the pages.
    for (suite in listOf("integrationTestImplementation", "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform")) {
            capabilities {
                requireCapability("org.veridger:ledger-test-platform-browser")
            }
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

// The DB-free helpers of the small tests (the signatures of the update) are used by the other suites.
for (suite in listOf("integrationTest", "repositoryScanTest")) {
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
    // The Host allow list tests send a Host header that differs from the address they connect to.
    jvmArgs("-Djdk.httpclient.allowRestrictedHeaders=host")
    // the test of the pages in the browser puts axe-core of the frontend's packages into them
    dependsOn("frontendInstall")
    inputs.file("frontend/node_modules/axe-core/axe.min.js").withPropertyName("axe").withPathSensitivity(PathSensitivity.RELATIVE)
}

// The tests that open every part of every page in the browser, one for each device and tagged with it, take most of the time of
// the suite, so the CI runs each on a runner of its own: -Pledger.test.openedParts=phone, tablet or desktop runs that one alone,
// none runs all other tests. Without the property all tests run. -Pledger.test.openedPartsShard=2/3 with it walks the second
// of three shards of the pages; all shards of a device together walk all of them.
val openedParts = providers.gradleProperty("ledger.test.openedParts").orNull
val openedDevices = listOf("phone", "tablet", "desktop")
require(openedParts == null || openedParts == "none" || openedParts in openedDevices) {
    "ledger.test.openedParts must be one of $openedDevices or none, but is '$openedParts'"
}
val openedPartsShard = providers.gradleProperty("ledger.test.openedPartsShard").orNull
require(openedPartsShard == null || openedParts in openedDevices &&
        Regex("[1-9][0-9]?/[1-9][0-9]?").matches(openedPartsShard) &&
        openedPartsShard.substringBefore('/').toInt() <= openedPartsShard.substringAfter('/').toInt()) {
    "ledger.test.openedPartsShard must be number/count with ledger.test.openedParts of a device, but is '$openedPartsShard'"
}
// The other tests of that class run one after the other and take longer than all other classes of the suite, so on Ubuntu the CI
// gives them two runners: -Pledger.test.browserPages=korean runs the walk of the Korean pages, rest all others of the class, and none
// the suite without the class. It goes with ledger.test.openedParts=none.
val browserPages = providers.gradleProperty("ledger.test.browserPages").orNull
require(browserPages == null || openedParts == "none" && browserPages in listOf("none", "rest", "korean")) {
    "ledger.test.browserPages must be none, rest or korean with ledger.test.openedParts=none, but is '$browserPages'"
}
tasks.named<Test>("integrationTest") {
    val pagesTest = "org.veridger.admin.PagesInTheBrowserTest"
    val koreanWalk = "$pagesTest.koreanPagesFitEveryWindow"
    if (browserPages == "none") {
        filter.excludeTestsMatching(pagesTest)
    } else if (browserPages != null) {
        filter.includeTestsMatching(if (browserPages == "korean") koreanWalk else pagesTest)
        if (browserPages == "rest") {
            filter.excludeTestsMatching(koreanWalk)
        }
        extensions.configure<JacocoTaskExtension> {
            destinationFile = layout.buildDirectory.file("jacoco/integrationTest-browser-$browserPages.exec").get().asFile
        }
    }
    if (openedPartsShard != null) {
        systemProperty("ledger.test.opened-parts-shard", openedPartsShard)
    }
    if (openedParts == "none") {
        useJUnitPlatform { excludeTags(*openedDevices.map { "opened-parts-$it" }.toTypedArray()) }
    } else if (openedParts != null) {
        useJUnitPlatform { includeTags("opened-parts-$openedParts") }
        // the CI puts the coverage files of all its runners into one folder, so this one has a name of its own
        extensions.configure<JacocoTaskExtension> {
            val shardName = openedPartsShard?.let { "-" + it.replace("/", "of") }.orEmpty()
            destinationFile = layout.buildDirectory.file("jacoco/integrationTest-opened-$openedParts$shardName.exec").get().asFile
        }
        // the two walks of a desktop, in English and in Korean, run at the same time
        if (openedParts == "desktop") {
            ConcurrentClasses.fixed(this, 2)
        }
    }
}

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

// The React pages. Node.js and npm come from the PATH, and npm takes the packages from the registry that the machine is set to.
// The command is the file that the first folder of the PATH with npm can run: the script npm.cmd where the folder has one (the
// file npm beside it is no program there), else npm. With none the tasks fail when they run, naming npm.
val npm = System.getenv("PATH").orEmpty().split(File.pathSeparator)
    .map { it.removeSurrounding("\"") }.filter { it.isNotEmpty() }
    .flatMap { folder -> listOf(File(folder, "npm.cmd"), File(folder, "npm")) }
    .firstOrNull { it.isFile && it.canExecute() }?.absolutePath ?: "npm"
val frontendInstall = tasks.register<Exec>("frontendInstall") {
    description = "Installs the npm packages of the React pages as the lock file names them."
    workingDir = file("frontend")
    commandLine(npm, "ci", "--no-audit", "--no-fund")
    inputs.files("frontend/package.json", "frontend/package-lock.json", "frontend/.npmrc")
        .withPropertyName("packages").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file("frontend/node_modules/.package-lock.json")
}
val frontendBuild = tasks.register<Exec>("frontendBuild") {
    description = "Checks the types of the React pages and bundles them."
    dependsOn(frontendInstall)
    workingDir = file("frontend")
    commandLine(npm, "run", "build")
    inputs.files(fileTree("frontend") { exclude("node_modules/**") }, fileTree("src/main/resources/messages"),
        fileTree("../ledger-domain/src/main/resources/messages"), "src/main/resources/static/favicon.svg")
        .withPropertyName("sources").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(layout.buildDirectory.dir("frontend"))
    outputs.cacheIf { true }
}
val frontendCoverage = layout.buildDirectory.dir("reports/frontend-coverage")
// which test of the pages checks which test case
val frontendManifest = rootDir.resolve("build/veridger/admin-web-manifest.ndjson")
val frontendTest = tasks.register<Exec>("frontendTest") {
    group = "verification"
    description = "Runs the tests of the React pages and measures what they reach."
    dependsOn(frontendInstall)
    workingDir = file("frontend")
    commandLine(npm, "test", "--", "--coverage")
    // which test checks which test case, and the results, beside the files of the other suites
    val ledgerFiles = rootDir.resolve("build/veridger")
    val results = ledgerFiles.resolve("admin-web-results.ndjson")
    environment(mapOf("VERIDGER_MANIFEST_OUT" to frontendManifest.path, "VERIDGER_RESULTS_OUT" to results.path,
        "VERIDGER_SUITE" to "admin-web", "VERIDGER_PROJECT_ROOT" to rootDir.path))
    inputs.files(frontendBuild.map { it.inputs.files }).withPropertyName("sources").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(frontendCoverage)
    outputs.files(frontendManifest, results)
}
tasks.check { dependsOn(frontendTest) }
// The accessibility rules of the markup (the jsx-a11y rules of oxlint); a warning fails the build as an error does.
val frontendLintReport = layout.buildDirectory.file("reports/frontend-lint/oxlint.txt")
val frontendLint = tasks.register<Exec>("frontendLint") {
    group = "verification"
    description = "Checks the React pages against the accessibility rules."
    dependsOn(frontendInstall)
    workingDir = file("frontend")
    commandLine(npm, "run", "lint")
    inputs.files(fileTree("frontend/src"), "frontend/.oxlintrc.json", "frontend/package.json", "frontend/package-lock.json")
        .withPropertyName("sources").withPathSensitivity(PathSensitivity.RELATIVE)
    // a run that passed leaves this file, which tells Gradle that the same sources need no second run
    val report = frontendLintReport
    outputs.file(report).withPropertyName("report")
    doLast { report.get().asFile.writeText("passed\n") }
}
tasks.check { dependsOn(frontendLint) }
// a test of the pages without the number of a test case fails the build as a Java test without one does
tasks.named<VerifyTestCases>("verifyTestCases") {
    manifests.from(frontendManifest)
    dependsOn(frontendTest)
}

// the same check for a job of the CI that runs the tests of the pages alone, without the Java tests of this module
tasks.register<VerifyTestCases>("verifyFrontendTestCases") {
    group = "verification"
    description = "Runs the tests of the React pages and fails when one names no test case of the ledger."
    manifests.from(frontendManifest)
    dependsOn(frontendTest)
}

// tests of this suite read this script and the workflow of the CI
tasks.named<Test>("repositoryScanTest") {
    inputs.file("build.gradle.kts").withPropertyName("buildScript").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file("../.github/workflows/repository-checks.yml").withPropertyName("workflow")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

sonar {
    properties {
        property("sonar.sources", "src/main/java,frontend/src")
        property("sonar.tests", (properties["sonar.tests"] as Iterable<*>) + "frontend/test")
        // the report of this machine, and the ones that the test jobs of the CI hand over
        property("sonar.javascript.lcov.reportPaths", listOf("${frontendCoverage.get()}/lcov.info",
            rootDir.resolve("build/jacoco-ci/ubuntu/ledger-admin-web/build/reports/frontend-coverage/lcov.info"),
            rootDir.resolve("build/jacoco-ci/windows/ledger-admin-web/build/reports/frontend-coverage/lcov.info")).joinToString(","))
    }
}

tasks.processResources {
    from(generateVersionProperties)
    from(frontendBuild) { into("static") }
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

// The jar for the system test, which runs the program.
val programJar = configurations.register("programJar") { isCanBeResolved = false }
artifacts.add(programJar.name, tasks.bootJar)
