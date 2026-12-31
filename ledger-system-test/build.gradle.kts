import org.veridger.gradle.ConcurrentClasses
import org.veridger.gradle.JarPathProperty
import org.veridger.gradle.TestSuites

// The system test of the packaged product: test code only (the suite of large tests, src/systemTest/java), no main
// code, and no module depends on this one. The tests start the built jars of ledger-cli and ledger-mcp-server and the hook jar
// as separate Java processes and reach the server with the MCP Java SDK client, against the local PostgreSQL instance.

plugins {
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
}

// The jars that the tests start, each from the module that builds it: the programs, the client hook (the light client
// ledger-client-hook.jar with the resident program next to it), and the test adapter that a user of the product puts on the class
// path of their JUnit tests.
val startedJars = configurations.register("startedJars") {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    for (program in listOf(":ledger-cli", ":ledger-server-tool", ":ledger-mcp-server", ":ledger-admin-web")) {
        startedJars(project(path = program, configuration = "programJar"))
    }
    startedJars(project(path = ":ledger-client-resident", configuration = "hookRuntime"))
    startedJars(project(":ledger-test-adapter"))
    // The test database support: the settings of the database and the passwords read from their files, the name of a test
    // schema, and the PostgreSQL JDBC driver (a test fixture dependency: the tests connect as the owner to read the rows).
    systemTestImplementation(testFixtures(project(":ledger-database")))
    // ChildEnvironment: the variables of the programs that a test starts in the place of a user.
    systemTestImplementation(testFixtures(project(":ledger-attestation")))
    // The waits of the test platform, and of its database part the transaction that a test holds open.
    systemTestImplementation(project(":ledger-test-platform"))
    systemTestImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-database")
        }
    }
    // The headless browser in which the owner of the installed product reads and handles the ledger.
    systemTestImplementation(project(":ledger-test-platform")) {
        capabilities {
            requireCapability("org.veridger:ledger-test-platform-browser")
        }
    }
    // The MCP Java SDK client (the SDK the server runs on) and the Jackson 3 mapper it writes JSON with (Boot BOM).
    systemTestImplementation(libs.mcp.sdk)
    systemTestImplementation("tools.jackson.core:jackson-databind")
}

// The tests of the installed services install them on the host, so they run one after the other and take most of the time of the
// suite on Windows. The CI shares them between two runners (-Pledger.test.serviceAccountShard=1/2 or 2/2) and runs the other
// tests of the suite on a third one (none). Without the property all tests run.
val serviceAccountShard = providers.gradleProperty("ledger.test.serviceAccountShard").orNull
val serviceAccountShards = mapOf(
    "1/2" to listOf("aNewInstallationRunsEachServiceUnderItsOwnAccount", "anInstallationOfLocalServiceIsChangedToVirtualAccounts"),
    "2/2" to listOf("anInstallationWithOAuthIsChangedToVirtualAccounts", "theUpdaterMakesTheCachesThatTheServicesStartWith"),
)
require(serviceAccountShard == null || serviceAccountShard == "none" || serviceAccountShard in serviceAccountShards) {
    "ledger.test.serviceAccountShard must be one of ${serviceAccountShards.keys} or none, but is '$serviceAccountShard'"
}
tasks.named<Test>("systemTest") {
    val serviceAccountTest = "org.veridger.system.ServiceAccountSystemTest"
    if (serviceAccountShard == "none") {
        filter.excludeTestsMatching(serviceAccountTest)
    } else if (serviceAccountShard != null) {
        serviceAccountShards.getValue(serviceAccountShard).forEach { filter.includeTestsMatching("$serviceAccountTest.$it") }
        // the CI puts the coverage files of all its runners into one folder, so this one has a name of its own
        extensions.configure<JacocoTaskExtension> {
            val name = "jacoco/systemTest-service-accounts-${serviceAccountShard.replace("/", "of")}.exec"
            destinationFile = layout.buildDirectory.file(name).get().asFile
        }
    }
    // The classes share one installation (MCP server, admin web, CLI, resident hook). PackagedProductSystemTest installs, restarts
    // and stops one of its own. Each is on a schema and ports of its own, with pools of two connections. The child JVMs set how
    // many classes run at the same time. Fixed, also when -Pledger.test.forks is passed.
    ConcurrentClasses.fixed(this, 4)
    // Those programs together take several gigabytes, so the suite does not run beside the other test tasks but when they are done.
    mustRunAfter(TestSuites.ofEveryModule(project) - path)
    // The paths are passed in, never guessed. The jars are inputs, so a change of a product jar runs the test again
    // (the database is an input too, which is why the test is never up to date, see DatabaseTestsPlugin).
    for ((property, prefix) in mapOf(
        "ledger.cli.jar" to "ledger-cli.",
        "ledger.server-tool.jar" to "ledger-server-tool",
        "ledger.mcp.jar" to "ledger-mcp-server",
        "ledger.admin.jar" to "ledger-admin-web",
        "ledger.hook.jar" to "ledger-client-hook",
        "ledger.test-adapter.jar" to "ledger-test-adapter",
    )) {
        jvmArgumentProviders.add(objects.newInstance<JarPathProperty>().apply {
            jars.from(startedJars)
            propertyName = property
            filePrefix = prefix
        })
    }
    // The test adapters of Python and JavaScript are released beside the jars: the tests run the files of this repository.
    val adapters = rootDir.resolve("adapters")
    inputs.files(fileTree(adapters) { include("js/*.js", "pytest/*.py") }).withPropertyName("adapters")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("ledger.test.adapters", adapters.absolutePath)
    // The installer lists the digests of the WinSW that it accepts; the test of its services takes them from there.
    val installer = rootDir.resolve("deploy/install.cmd")
    inputs.file(installer).withPropertyName("installer").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("ledger.test.installer", installer.absolutePath)
    // The version of the build: the served descriptions of the tools and the instructions carry it.
    systemProperty("ledger.test.project-version", project.version.toString())
    // A bundle of older descriptions (the format of messages/mcp.properties) to check in place of the served ones, to verify
    // that description-drift checks fail when a behavior change leaves stale text behind. It is given on the command line:
    // -Pledger.system.tool-descriptions=<file>. Nothing is injected into the server.
    providers.gradleProperty("ledger.system.tool-descriptions").orNull?.let {
        systemProperty("ledger.system.tool-descriptions", it)
    }
}
