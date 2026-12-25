rootProject.name = "veridger"

pluginManagement {
    // The convention plugins of the modules (org.veridger.gradle): see build-logic/settings.gradle.kts.
    includeBuild("build-logic")
}

dependencyResolutionManagement {
    // Every repository is declared here once; a module that declares its own fails the build. Gradle 9.9.4 still marks
    // dependencyResolutionManagement.repositories and RepositoriesMode @Incubating; Gradle's best practices name them the preferred
    // way to declare repositories (best_practices_dependencies.html#set_up_repositories_in_settings), and the wrapper pins the
    // Gradle version, so a change of this API can only arrive with a reviewed upgrade of the wrapper.
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

// ledger-system-test contains only test code: it starts the built jars of the other modules.
// ledger-seed holds the seed bundle (the initial data of a new installation, read from two text files on the classpath).
// ledger-command-line holds the command line machinery and the helpers that the commands of the client and of the server share.
// ledger-client-commands holds the commands of the client side; it depends on no module of the server.
// ledger-server-tool holds the commands of the server side: the work of the owner on the ledger database, the installation, the updates.
// ledger-cli is the program ledger-cli.jar: it hands a command line to the side that has the command.
// ledger-web holds the request body limit filter that ledger-mcp-server and ledger-admin-web share (servlet code, which
// ledger-application may not hold).
// ledger-release holds release signature/checksum verification, SemVer, and the bounded downloader (it needs ledger-files only, no Spring).
// ledger-test-format holds the readers and the writer of the files of tests, which the server and the client side share (no Spring,
// no database).
// ledger-test-platform contains only test code: the support that the tests of every module share (the test database first).
include("ledger-domain", "ledger-attestation", "ledger-files", "ledger-release", "ledger-web", "ledger-test-format", "ledger-database",
    "ledger-application", "ledger-mcp-server", "ledger-admin-web", "ledger-command-line", "ledger-client-commands",
    "ledger-server-tool", "ledger-cli", "ledger-seed", "ledger-hook-client", "ledger-client-resident",
    "ledger-test-adapter", "ledger-system-test", "ledger-arch-checks", "ledger-test-platform")
