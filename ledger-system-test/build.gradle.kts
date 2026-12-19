// The system test of the packaged product: test code only (the suite of large tests, src/systemTest/java), no main
// code, and no module depends on this one. The tests start the built jars of ledger-cli and ledger-mcp-server and the hook jar
// as separate Java processes and reach the server with the MCP Java SDK client, against the local PostgreSQL instance.

// the bootJar tasks of the two applications are looked up here, so the projects are configured first
plugins {
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
}

evaluationDependsOn(":ledger-cli")
evaluationDependsOn(":ledger-mcp-server")
// the admin web is not started here; its built jar is inspected to verify no JDBC driver is bundled
evaluationDependsOn(":ledger-admin-web")

// The built client hook (the light client ledger-client-hook.jar with the resident program next to it); the same arrangement as
// in ledger-mcp-server (the stageHookRuntime task of the hook module).
evaluationDependsOn(":ledger-client-hook")

// The built migration tool jar (ledger-migrate-1x.jar): started as a process and inspected; the one place a
// build script names the tool, as the system test starts the jars of all programs.
evaluationDependsOn(":ledger-migrate-1x")

dependencies {
    // The test database support: the settings of the database and the passwords read from their files, the name of a test
    // schema, and the PostgreSQL JDBC driver (a test fixture dependency: the tests connect as the owner to read the rows).
    systemTestImplementation(testFixtures(project(":ledger-database")))
    // The waits of the test platform (its main part only: no database support of its own, no Spring).
    systemTestImplementation(project(":ledger-test-platform"))
    // The MCP Java SDK client (the SDK the server runs on) and the Jackson 3 mapper it writes JSON with (Boot BOM).
    systemTestImplementation(libs.mcp.sdk)
    systemTestImplementation("tools.jackson.core:jackson-databind")
}

val hookRuntime = project(":ledger-client-hook").tasks.named<Copy>("stageHookRuntime")
val cliJar = project(":ledger-cli").tasks.named<Jar>("bootJar")
val mcpJar = project(":ledger-mcp-server").tasks.named<Jar>("bootJar")
val adminJar = project(":ledger-admin-web").tasks.named<Jar>("bootJar")
val migrateJar = project(":ledger-migrate-1x").tasks.named<Jar>("bootJar")

tasks.named<Test>("systemTest") {
    dependsOn(cliJar, mcpJar, adminJar, hookRuntime, migrateJar)
    // Each system test class starts its own installation (MCP server, admin web, CLI, resident hook, migrator) on a schema and
    // free ports of its own, with pools of two connections: two classes run at a time, in two JVMs, and the child JVMs of both
    // stay within the memory and the processors of a developer machine and of a CI runner, and within the connection limit of
    // the accounts of the test database. Fixed, also when -Pledger.test.forks is passed.
    maxParallelForks = 2
    // The paths are passed in, never guessed. The jars are inputs, so a change of a product jar runs the test again
    // (the database is an input too, which is why the test is never up to date, see the root build).
    inputs.files(cliJar, mcpJar, adminJar, hookRuntime, migrateJar)
    // the paths are known at configuration time (the archive file of a jar task), no configuration is resolved
    systemProperty("ledger.cli.jar", cliJar.flatMap { it.archiveFile }.get().asFile.absolutePath)
    systemProperty("ledger.mcp.jar", mcpJar.flatMap { it.archiveFile }.get().asFile.absolutePath)
    systemProperty("ledger.admin.jar", adminJar.flatMap { it.archiveFile }.get().asFile.absolutePath)
    systemProperty("ledger.hook.jar", hookRuntime.get().destinationDir.resolve("ledger-client-hook.jar").absolutePath)
    systemProperty("ledger.migrate.jar", migrateJar.flatMap { it.archiveFile }.get().asFile.absolutePath)
    // The version of the build: the served descriptions of the tools and the instructions carry it.
    systemProperty("ledger.test.project-version", project.version.toString())
    // A bundle of older descriptions (the format of messages/mcp.properties) to check in place of the served ones, to verify
    // that description-drift checks fail when a behavior change leaves stale text behind. It is given on the command line:
    // -Pledger.system.tool-descriptions=<file>. Nothing is injected into the server.
    providers.gradleProperty("ledger.system.tool-descriptions").orNull?.let {
        systemProperty("ledger.system.tool-descriptions", it)
    }
}
