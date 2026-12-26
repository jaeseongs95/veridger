import org.veridger.gradle.ConcurrentClasses

// The resident program of the client hook: one executable Spring Boot jar, ledger-hook-resident.jar, started by the light
// client (module ledger-hook-client, ledger-client-hook.jar) with `java -jar ledger-hook-resident.jar start <state-folder> <build>`.
// It keeps running between host calls and answers each call with pre-initialized Spring/Jackson beans so startup cost is paid once.
// The hook is a Spring Boot application without a web server: bootJar builds the executable jar, and Spring Boot AOT (processAot)
// pre-computes bean definitions at build time to skip runtime ASM scanning and condition probing.
plugins {
    id("veridger.mutation-tests")
    id("veridger.java-module")
    // The process tests hold the resident program to the real budget of a host call: they run alone (TimedProcessTestsPlugin).
    id("veridger.timed-process-tests")
    // Spring Boot Gradle plugin: bootJar builds the one executable jar (java -jar ledger-client-hook.jar); version managed at the root.
    id("org.springframework.boot")
    // Beans made ready at build time: the program starts faster (ResidentLauncher turns it on).
    id("org.springframework.boot.aot")
}

val residentJarName = "ledger-hook-resident.jar"
val clientJarName = "ledger-client-hook.jar"

dependencies {
    // The embedded Tomcat and Spring MVC: the local server of the resident program.
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // The HTTP client that sends the MCP requests of the agents on to the server.
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    // Jackson 3 (tools.jackson) with the JsonMapper that Boot configures (the settings are spring.jackson.* in application.properties).
    implementation("org.springframework.boot:spring-boot-starter-jackson")

    // The attestation token and the Ed25519 key text forms (pure JDK): the hook signs with them, the server verifies
    // with the same classes. bootJar packs the project jar of this module into BOOT-INF/lib.
    implementation(project(":ledger-attestation"))
    // Owner-only POSIX/ACL key-folder and key-file protection, shared with the server and the CLI.
    implementation(project(":ledger-files"))
    // The wire format, the state folder and the address file that the light client and this program both use (of the JDK
    // java.base only; the module also depends on ledger-files and on JNA for its Windows process boundary).
    implementation(project(":ledger-hook-client"))
    // The file transfers of ledger-cli, which the file tools of the agents use too. The hook reaches no database: what that module
    // brings for one stays out of the jar.
    implementation(project(":ledger-client-commands")) {
        exclude(group = "org.springframework.data")
        exclude(group = "org.springframework", module = "spring-tx")
    }

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the key store, the key files, the dialects and the runner on plain values and temporary folders, and the
    //    helpers that start the built jar, which the other suites share;
    //  - src/integrationTest: the hook in process on the one shared context of its beans (HookFixture), the bean slices of Spring Boot,
    //    the loopback server of the resident program, the built jar and the staged plugins as files;
    //  - src/processTest: the built jar and the resident program started as processes, and the installer that starts it;
    //  - src/repositoryScanTest: the architecture and design rules of the sources.
    // The hook uses nothing of the domain module itself, not even in its tests.
    for (suite in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        // ApplicationContextRunner and the other test support of Spring Boot (bean slice tests).
        suite("org.springframework.boot:spring-boot-starter-test")
        // The shared architecture and source rules (package org.veridger.testing) of the test platform.
        suite(project(":ledger-test-platform"))
        // The contract vectors (author format, tool names) live in the attestation test fixtures; the server tests against the
        // same vectors: the hook and the server are two programs that each define those, so one set of files keeps them equal.
        suite(testFixtures(project(":ledger-attestation")))
        suite(testFixtures(project(":ledger-files")))
        // The values of the release options that every entry point accepts and refuses.
        suite(testFixtures(project(":ledger-release")))
    }
    // ArchUnit 1.5.1: not in the Boot BOM, see gradle/libs.versions.toml; checks the hook's no-network/no-file rules.
    repositoryScanTestImplementation(libs.archunit)
}

// The resident program lies next to the light client in the plugin folder (ResidentJar.FILE_NAME); the hosts call the light client.
// The plain jar of the module (classifier "plain", not executable) is not used by anything.
tasks.bootJar {
    archiveFileName = residentJarName
    includeTools = false
    // On Windows install-hook holds the folders it writes into through JNA (WindowsPinnedDirectory of ledger-files). Java 25
    // restricts native access unless enabled, so the executable jar declares Enable-Native-Access in its manifest (JEP 472)
    // to avoid stderr warnings when launched with `java -jar`.
    manifest {
        attributes("Enable-Native-Access" to "ALL-UNNAMED")
    }
    // The license and notice texts of each dependency stay in the jar under META-INF/third-party/<jar>/, as they did in the
    // hand-merged jar of the earlier versions (the dependency jars themselves are nested unchanged in BOOT-INF/lib, each with
    // its own META-INF; this copy keeps them in one place that a reader of the jar finds without opening the nested jars).
    // The dependency jars (Jackson, the Spring libraries and the project jar of ledger-attestation) are built before they are read.
    dependsOn(configurations.runtimeClasspath)
    val licenseFiles = listOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*-LICENSE")
    configurations.runtimeClasspath.get().filter { it.name.endsWith(".jar") }.forEach { dependency ->
        from(zipTree(dependency)) {
            include(licenseFiles)
            eachFile { path = "META-INF/third-party/${dependency.nameWithoutExtension}/$name" }
            includeEmptyDirs = false
        }
    }
}

// The light client jar of the other module, which the plugin directories and the tests need.
val hookClientJar = configurations.create("hookClientJar") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    add("hookClientJar", project(mapOf("path" to ":ledger-hook-client", "configuration" to "hookClientJar")))
}

// The jar of the resident program for ledger-cli.jar, which carries the same file: the two then have the same build (ResidentJar).
val residentJar = configurations.register("residentJar") { isCanBeResolved = false }
artifacts.add(residentJar.name, tasks.bootJar)

// Plugin directories for the three hosts: manifests and README of clients/<client> plus lib/<both jars>.
// build/client-plugins/<client> is what the installation copies to the host's plugin location.
val stagedClients = listOf("claude", "codex", "antigravity")
val stageTasks = stagedClients.map { client ->
    tasks.register<Copy>("stage${client.replaceFirstChar { it.uppercase() }}Plugin") {
        group = "distribution"
        description = "Stages the $client plugin directory with lib/$clientJarName and lib/$residentJarName."
        from(rootDir.resolve("clients/$client"))
        from(tasks.bootJar) { into("lib") }
        from(hookClientJar) { into("lib") }
        into(layout.buildDirectory.dir("client-plugins/$client"))
        includeEmptyDirs = false
    }
}
// The two jars of the hook next to each other (the light client finds the resident program beside itself): what the tests of the
// server and the system test start as "the hook jar". A plugin directory has them in lib/ (the tasks above).
val stageHookRuntime = tasks.register<Copy>("stageHookRuntime") {
    group = "distribution"
    description = "Copies $clientJarName and $residentJarName next to each other for the tests of the other modules."
    from(tasks.bootJar)
    from(hookClientJar)
    into(layout.buildDirectory.dir("hook-runtime"))
}
val hookRuntime = configurations.register("hookRuntime") { isCanBeResolved = false }
for (jar in listOf(clientJarName, residentJarName)) {
    artifacts.add(hookRuntime.name, stageHookRuntime.map { it.destinationDir.resolve(jar) })
}
val stageClientPlugins = tasks.register("stageClientPlugins") {
    group = "distribution"
    description = "Stages all three client plugin directories."
    dependsOn(stageTasks)
}
tasks.assemble { dependsOn(stageClientPlugins) }

// The DB-free helpers of the small tests (the workspace, the fixture of the hook in process, the launchers of the built jar) are used
// by the other suites too.
for (suite in listOf("integrationTest", "processTest", "repositoryScanTest")) {
    sourceSets.named(suite) {
        compileClasspath += sourceSets.test.get().output
        runtimeClasspath += sourceSets.test.get().output
    }
}

tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("ledger.test.project-version", project.version.toString())
}

// The tests that read the built jars and the staged plugins, or start them as processes.
tasks.withType<Test>().matching { it.name in setOf("integrationTest", "processTest", "timedProcessTest") }.configureEach {
    dependsOn(tasks.bootJar, stageClientPlugins)
    // What the tests read besides their class path, so that a change of it runs them again: the jar, the staged plugin
    // directories, the manifests of the clients, and an optional older JDK on the machine.
    inputs.files(tasks.bootJar).withPropertyName("residentJar").withPathSensitivity(PathSensitivity.NONE)
    inputs.files(hookClientJar).withPropertyName("clientJar").withPathSensitivity(PathSensitivity.NONE)
    inputs.dir(layout.buildDirectory.dir("client-plugins")).withPropertyName("stagedPlugins").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("clients")).withPropertyName("clients").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("deploy")).withPropertyName("deploy").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("olderJava", providers.environmentVariable("LEDGER_HOOK_OLDER_JAVA").orElse(""))
    // The tests start the real jar and read the manifests; the paths are passed in, never guessed.
    // ledger.hook.jar is the light client that a host runs, in a staged plugin folder with the resident program next to it
    // (the client finds the program beside itself); ledger.hook.resident.jar is the resident program (Spring Boot jar).
    systemProperty("ledger.hook.jar", layout.buildDirectory.file("client-plugins/codex/lib/$clientJarName").get().asFile.absolutePath)
    val residentJarFile = tasks.bootJar.flatMap { it.archiveFile }
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dledger.hook.resident.jar=${residentJarFile.get().asFile.absolutePath}")
    })
    systemProperty("ledger.hook.staging", layout.buildDirectory.dir("client-plugins").get().asFile.absolutePath)
    systemProperty("ledger.hook.clients", rootDir.resolve("clients").absolutePath)
    // The installers of deploy/ run for real in a test home folder.
    systemProperty("ledger.deploy.dir", rootDir.resolve("deploy").absolutePath)
}

tasks.named<Test>("integrationTest") {
    // Thousands of small calls, each with a working folder, a key store and a clock of its own: four threads compute them.
    ConcurrentClasses.fixed(this, 4)
    // The tests start the program in the test JVM: it puts no icon on the desktop of the developer.
    systemProperty("java.awt.headless", "true")
}
tasks.named<Test>("processTest") {
    // The tests wait for the real Java processes that they start.
    ConcurrentClasses.fixed(this, 3)
}
// Not cached: the tests start the real jar as processes, whose results depend on the machine they run on (the JDK, the file system,
// the installers), inputs that Gradle cannot see. An unchanged run may still be up to date.
tasks.withType<Test>().matching { it.name in setOf("processTest", "timedProcessTest") }.configureEach {
    outputs.doNotCacheIf("the tests start real java processes") { true }
}
