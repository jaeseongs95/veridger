// The commands of the server side: the work of the owner on the ledger database, and the installation, the updates and the care of the
// server. They run on the computer of the server.
import org.veridger.gradle.ConcurrentClasses
import org.veridger.gradle.JarPathProperty

plugins {
    id("veridger.mutation-tests")
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
    `java-test-fixtures`
    // Spring Boot Gradle plugin: bootJar builds the one executable jar (java -jar ledger-server-tool.jar); version managed at the root.
    id("org.springframework.boot")
}

dependencies {
    api(project(":ledger-command-line"))
    // The ledger services (key registration ...) with the database module (Spring Data JDBC, Hikari; no JDBC driver) and the
    // domain: the same modules the admin web uses for its console. The database beans exist only when a JDBC driver is registered
    // (org.veridger.servertool.database), because secret-set and driver-register must run before any JDBC driver exists on this machine.
    implementation(project(":ledger-application"))
    // the time zone of the JVM (JvmZone)
    implementation(project(":ledger-database"))
    // Bean Validation for the @Validated settings records: a bad value stops the startup (version from the Boot BOM)
    implementation("org.springframework.boot:spring-boot-starter-validation")
    // Reads and fingerprints the public key of a session key (JDK only, shared with the hook and the server).
    implementation(project(":ledger-attestation"))
    // Release signature/checksum verification, SemVer, and bounded HTTPS downloader (shared with admin web).
    implementation(project(":ledger-release"))
    // The reader of the seed (the initial data of a new installation).
    implementation(project(":ledger-seed"))
    implementation("tools.jackson.core:jackson-databind")

    // The tests by size: src/test (small: the commands, the secret store and the deploy files on plain values, temporary folders and
    // mocks), src/integrationTest (the commands on the application and the test PostgreSQL instance), src/processTest (the shipped
    // installer, updater and signature scripts in child processes, and child JVMs) and src/repositoryScanTest (source rules).
    for (suite in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
        suite(testFixtures(project(":ledger-command-line")))
        suite(testFixtures(project(":ledger-attestation")))
        suite(testFixtures(project(":ledger-files")))
        suite(testFixtures(project(":ledger-release")))
        suite(testFixtures(project(":ledger-domain")))
        suite("org.springframework.boot:spring-boot-starter-test")
    }
    integrationTestImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    // The empty schemas of the migration tests, the scan filter of the product's data source and the driver registration.
    integrationTestImplementation(testFixtures(project(":ledger-database")))
    // The program of the server side as the tests start it (CliExtension), with the ledger of a test database.
    integrationTestImplementation(testFixtures(project(path)))
    processTestImplementation(testFixtures(project(path)))
    testFixturesApi(testFixtures(project(":ledger-command-line")))
    testFixturesApi(testFixtures(project(":ledger-database")))
    testFixturesApi(testFixtures(project(":ledger-domain")))
    testFixturesApi(project(":ledger-application"))
    testFixturesApi(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    repositoryScanTestImplementation(libs.archunit)
}

tasks.bootJar {
    archiveFileName = "ledger-server-tool.jar"
    // On Windows this program resolves well-known account SIDs via JNA in WindowsAccountNames (ledger-files). Java 25
    // restricts native access unless enabled, so the executable jar declares Enable-Native-Access in its manifest (JEP 472)
    // to avoid stderr warnings when launched with `java -jar`.
    manifest {
        attributes("Enable-Native-Access" to "ALL-UNNAMED")
    }
}

// The jar for the tests of another module that run the program.
val programJar = configurations.consumable("programJar")
artifacts.add(programJar.name, tasks.bootJar)

// The helpers of the small tests are used by the other suites too.
for (suite in listOf("integrationTest", "processTest", "repositoryScanTest")) {
    sourceSets.named(suite) {
        compileClasspath += sourceSets.test.get().output
        runtimeClasspath += sourceSets.test.get().output
    }
}

// Tests of effective Windows service account rights and well-known account SIDs call the Windows API via JNA, which Java 25 restricts
// unless native access is enabled; the executable jar allows it via manifest, while a test JVM receives the flag.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

// The tests that read the repository get its root passed in, never guessed. The files each suite reads are its inputs, so a change of
// one of them runs that suite again and a change of any other file does not.
val repositoryRoot = rootProject.layout.projectDirectory
val repositoryFiles = mapOf(
    // the build files of the programs, the sources of the commands and the two installers
    "integrationTest" to listOf("deploy/install.cmd", "deploy/install.sh", "ledger-*/build.gradle.kts",
        "ledger-server-tool/src/main/java/**/*.java", "ledger-client-commands/src/main/java/**/*.java"),
    // the shipped scripts that it runs
    "processTest" to listOf("deploy/**"),
)
for ((suite, files) in repositoryFiles) {
    tasks.named<Test>(suite) {
        systemProperty("ledger.docs.root", repositoryRoot.asFile.absolutePath)
        inputs.files(rootProject.fileTree(repositoryRoot) { include(files) })
            .withPropertyName("repositoryFiles").withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

// The host update migrates a database with the command line program of the new release, which this module does not build.
val cliJar = configurations.dependencyScope("cliJar")
val cliJarFiles = configurations.resolvable("cliJarFiles") { extendsFrom(cliJar.get()) }
dependencies {
    cliJar(project(path = ":ledger-cli", configuration = "programJar"))
}
tasks.named<Test>("integrationTest") {
    jvmArgumentProviders.add(objects.newInstance<JarPathProperty>().apply {
        jars.from(cliJarFiles)
        propertyName = "ledger.test.cli-jar"
        filePrefix = "ledger-cli"
    })
}

// The process tests spend their time waiting for the installers, updaters and child JVMs they start, each in a temporary folder of
// its own; the classes share no state that changes.
tasks.named<Test>("processTest") {
    ConcurrentClasses.fixed(this, 4)
}
