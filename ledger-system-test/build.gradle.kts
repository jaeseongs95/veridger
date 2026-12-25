import java.util.concurrent.Callable
import org.veridger.gradle.ConcurrentClasses

// The system test of the packaged product: test code only (the suite of large tests, src/systemTest/java), no main
// code, and no module depends on this one. The tests start the built jars of ledger-cli and ledger-mcp-server and the hook jar
// as separate Java processes and reach the server with the MCP Java SDK client, against the local PostgreSQL instance.

// the bootJar tasks of the two applications are looked up here, so the projects are configured first
plugins {
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
}

evaluationDependsOn(":ledger-cli")
evaluationDependsOn(":ledger-server-tool")
evaluationDependsOn(":ledger-mcp-server")
evaluationDependsOn(":ledger-admin-web")

// The built client hook (the light client ledger-client-hook.jar with the resident program next to it); the same arrangement as
// in ledger-mcp-server (the stageHookRuntime task of the hook module).
evaluationDependsOn(":ledger-client-resident")

// The test adapter that a user of the product puts on the class path of their JUnit tests: a test runs such tests with its jar.
evaluationDependsOn(":ledger-test-adapter")

dependencies {
    // The test database support: the settings of the database and the passwords read from their files, the name of a test
    // schema, and the PostgreSQL JDBC driver (a test fixture dependency: the tests connect as the owner to read the rows).
    systemTestImplementation(testFixtures(project(":ledger-database")))
    // The waits of the test platform (its main part only: no database support of its own, no Spring).
    systemTestImplementation(project(":ledger-test-platform"))
    // The light client of the hook: the tests that are not about it ask the installed resident program for a signature in their
    // own JVM, with the code that ledger-client-hook.jar runs. PackagedProductSystemTest starts that jar as a host does.
    systemTestImplementation(project(":ledger-hook-client"))
    // The MCP Java SDK client (the SDK the server runs on) and the Jackson 3 mapper it writes JSON with (Boot BOM).
    systemTestImplementation(libs.mcp.sdk)
    systemTestImplementation("tools.jackson.core:jackson-databind")
}

val hookRuntime = project(":ledger-client-resident").tasks.named<Copy>("stageHookRuntime")
val cliJar = project(":ledger-cli").tasks.named<Jar>("bootJar")
val serverToolJar = project(":ledger-server-tool").tasks.named<Jar>("bootJar")
val mcpJar = project(":ledger-mcp-server").tasks.named<Jar>("bootJar")
val adminJar = project(":ledger-admin-web").tasks.named<Jar>("bootJar")
val adapterJar = project(":ledger-test-adapter").tasks.named<Jar>("jar")

tasks.named<Test>("systemTest") {
    dependsOn(cliJar, serverToolJar, mcpJar, adminJar, hookRuntime, adapterJar)
    // The classes share one installation (MCP server, admin web, CLI, resident hook). PackagedProductSystemTest installs, restarts
    // and stops one of its own. Each is on a schema and ports of its own, with pools of two connections. The child JVMs set how
    // many classes run at the same time. Fixed, also when -Pledger.test.forks is passed.
    ConcurrentClasses.fixed(this, 4)
    // Those programs together take several gigabytes, so the suite does not run beside the other test tasks but when they are done.
    mustRunAfter(Callable {
        rootProject.allprojects.map { other ->
            other.tasks.withType<Test>().matching { it.path != path && it.name != "timedProcessTest" }
        }
    })
    // The paths are passed in, never guessed. The jars are inputs, so a change of a product jar runs the test again
    // (the database is an input too, which is why the test is never up to date, see the root build).
    inputs.files(cliJar, serverToolJar, mcpJar, adminJar, hookRuntime, adapterJar)
    // the paths are resolved lazily at execution time so parallel IDE sync does not realize other projects' bootJar tasks
    // without holding their project locks
    val cliJarFile = cliJar.flatMap { it.archiveFile }
    val serverToolJarFile = serverToolJar.flatMap { it.archiveFile }
    val mcpJarFile = mcpJar.flatMap { it.archiveFile }
    val adminJarFile = adminJar.flatMap { it.archiveFile }
    val adapterJarFile = adapterJar.flatMap { it.archiveFile }
    val hookJarFile = project(":ledger-client-resident").layout.buildDirectory.file("hook-runtime/ledger-client-hook.jar")
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "-Dledger.cli.jar=${cliJarFile.get().asFile.absolutePath}",
            "-Dledger.server-tool.jar=${serverToolJarFile.get().asFile.absolutePath}",
            "-Dledger.mcp.jar=${mcpJarFile.get().asFile.absolutePath}",
            "-Dledger.admin.jar=${adminJarFile.get().asFile.absolutePath}",
            "-Dledger.hook.jar=${hookJarFile.get().asFile.absolutePath}",
            "-Dledger.test-adapter.jar=${adapterJarFile.get().asFile.absolutePath}",
        )
    })
    // The version of the build: the served descriptions of the tools and the instructions carry it.
    systemProperty("ledger.test.project-version", project.version.toString())
    // A bundle of older descriptions (the format of messages/mcp.properties) to check in place of the served ones, to verify
    // that description-drift checks fail when a behavior change leaves stale text behind. It is given on the command line:
    // -Pledger.system.tool-descriptions=<file>. Nothing is injected into the server.
    providers.gradleProperty("ledger.system.tool-descriptions").orNull?.let {
        systemProperty("ledger.system.tool-descriptions", it)
    }
}
