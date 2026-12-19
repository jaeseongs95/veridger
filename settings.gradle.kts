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
// ledger-seed holds the seed bundle (the initial data of a new installation, read from two text files on the classpath) and is used by ledger-cli only.
// ledger-web holds the request body limit filter that ledger-mcp-server and ledger-admin-web share (servlet code, which
// ledger-application may not hold).
// ledger-test-platform contains only test code: the support that the tests of every module share (the test database first).
// ledger-migrate-1x is the tool that moves a 1.x installation to 2.0: it uses the
// domain, database and application modules, and no other module uses it.
include("ledger-domain", "ledger-attestation", "ledger-files", "ledger-web", "ledger-database", "ledger-application",
    "ledger-mcp-server", "ledger-admin-web", "ledger-cli", "ledger-seed", "ledger-hook-client", "ledger-client-hook", "ledger-migrate-1x",
    "ledger-test-adapter", "ledger-system-test", "ledger-arch-checks", "ledger-test-platform")
