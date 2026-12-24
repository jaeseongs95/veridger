import org.springframework.boot.gradle.tasks.aot.ProcessAot
import org.veridger.gradle.ConcurrentClasses

// The resident program of the client hook: one executable Spring Boot jar, ledger-hook-resident.jar, started by the light
// client (module ledger-hook-client, ledger-client-hook.jar) with `java -jar ledger-hook-resident.jar start <state-folder> <build>`.
// It keeps running between host calls and answers each call with pre-initialized Spring/Jackson beans so startup cost is paid once.
// The hook is a Spring Boot application without a web server: bootJar builds the executable jar, and Spring Boot AOT (processAot)
// pre-computes bean definitions at build time to skip runtime ASM scanning and condition probing.
plugins {
    id("veridger.java-module")
    // The process tests hold the resident program to the real budget of a host call: they run alone (TimedProcessTestsPlugin).
    id("veridger.timed-process-tests")
    // Spring Boot Gradle plugin: bootJar builds the one executable jar (java -jar ledger-client-hook.jar); version managed at the root.
    id("org.springframework.boot")
}

val residentJarName = "ledger-hook-resident.jar"
val clientJarName = "ledger-client-hook.jar"

configurations.implementation {
    // YAML, unused logging bridges, and Micrometer are excluded so cold CLI startup does not mount or scan unused jars.
    exclude(group = "org.yaml", module = "snakeyaml")
    exclude(group = "org.apache.logging.log4j", module = "log4j-to-slf4j")
    exclude(group = "org.apache.logging.log4j", module = "log4j-api")
    exclude(group = "org.slf4j", module = "jul-to-slf4j")
    exclude(group = "io.micrometer", module = "micrometer-observation")
    exclude(group = "io.micrometer", module = "micrometer-commons")
}

dependencies {
    // Declared in class-load frequency order so BOOT-INF/classpath.idx places the hottest nested jars first.
    implementation("tools.jackson.core:jackson-databind")
    implementation("tools.jackson.core:jackson-core")
    implementation("org.springframework:spring-core")
    implementation("org.springframework:spring-beans")
    implementation("org.springframework:spring-context")
    implementation("org.springframework.boot:spring-boot")
    // Spring Boot core, logging (SLF4J + Logback) and configuration properties binding; no web server, no JDBC, no data access.
    implementation("org.springframework.boot:spring-boot-starter")
    // Jackson 3 (tools.jackson) with the JsonMapper that Boot configures (JacksonAutoConfiguration, the settings are
    // spring.jackson.* in application.properties); the versions come from the Boot BOM (the JDK has no JSON parser).
    implementation("org.springframework.boot:spring-boot-starter-jackson")

    // The attestation token and the Ed25519 key text forms (pure JDK): the hook signs with them, the server verifies
    // with the same classes. bootJar packs the project jar of this module into BOOT-INF/lib.
    implementation(project(":ledger-attestation"))
    // Owner-only POSIX/ACL key-folder and key-file protection, shared with the server and the CLI.
    implementation(project(":ledger-files"))
    // The wire format, the state folder and the address file that the light client and this program both use (of the JDK
    // java.base only; the module also depends on ledger-files and on JNA for its Windows process boundary).
    implementation(project(":ledger-hook-client"))

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the key store, the key files, the dialects and the runner on plain values and temporary folders, and the
    //    helpers that start the built jar, which the other suites share;
    //  - src/integrationTest: the hook in process on the one shared context of its beans (HookFixture), the bean slices of Spring Boot,
    //    the loopback server of the resident program, the built jar and the staged plugins as files;
    //  - src/processTest: the built jar and the resident program started as processes, and the installer that starts it;
    //  - src/repositoryScanTest: the architecture and design rules of the sources.
    // The hook uses nothing of the domain module, not even in its tests (the hook jar is built from the runtime classpath).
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
    // The dialect beans are checked against the classes of the hook as well.
    integrationTestImplementation(libs.archunit)
}

val javaToolchains = extensions.getByType<JavaToolchainService>()
val javaExt = extensions.getByType<JavaPluginExtension>()

val processAot = tasks.register<ProcessAot>("processAot") {
    group = "build"
    description = "Generates Spring Boot AOT bean definitions for HookApplication."
    dependsOn(tasks.classes)
    applicationMainClass = "org.veridger.hook.Main"
    classpath(sourceSets.main.get().runtimeClasspath)
    sourcesOutput = layout.buildDirectory.dir("generated/aotSources")
    resourcesOutput = layout.buildDirectory.dir("generated/aotResources")
    classesOutput = layout.buildDirectory.dir("generated/aotClasses")
    groupId = project.group.toString()
    artifactId = project.name
    javaLauncher = javaToolchains.launcherFor(javaExt.toolchain)
}

val compileAotJava = tasks.register<JavaCompile>("compileAotJava") {
    group = "build"
    description = "Compiles generated Spring Boot AOT sources for the hook jar."
    dependsOn(processAot)
    source(processAot.flatMap { it.sourcesOutput })
    classpath = sourceSets.main.get().runtimeClasspath + files(processAot.flatMap { it.classesOutput })
    destinationDirectory = layout.buildDirectory.dir("classes/java/aot")
    javaCompiler = javaToolchains.compilerFor(javaExt.toolchain)
}

val springAotJar = tasks.register<Jar>("springAotJar") {
    group = "build"
    description = "Packages compiled Spring Boot AOT classes into a nested library jar for bootJar."
    archiveBaseName = "spring-aot"
    archiveVersion = project.version.toString()
    from(compileAotJava) {
        exclude("previous-compilation-data.bin")
    }
    from(processAot.flatMap { it.classesOutput })
    from(resources.text.fromString($$"org.veridger.hook.HookLoggingSystem$LogbackConfigurator\n")) {
        into("META-INF/services")
        rename { "ch.qos.logback.classic.spi.Configurator" }
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// The resident program lies next to the light client in the plugin folder (ResidentJar.FILE_NAME); the hosts call the light client.
// The plain jar of the module (classifier "plain", not executable) is not used by anything.
tasks.bootJar {
    archiveFileName = residentJarName
    includeTools = false
    classpath(springAotJar)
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
    dependsOn(configurations.runtimeClasspath, springAotJar)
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

// Plugin directories for the three hosts: manifests and README of clients/<client> plus lib/<both jars>.
// build/client-plugins/<client> is what the installation copies to the host's plugin location.
val stagedClients = listOf("claude", "codex", "antigravity")
val stageTasks = stagedClients.map { client ->
    tasks.register<Copy>("stage${client.replaceFirstChar { it.uppercase() }}Plugin") {
        group = "distribution"
        description = "Stages the $client plugin directory with lib/$clientJarName and lib/$residentJarName."
        from(rootProject.layout.projectDirectory.dir("clients/$client"))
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
    inputs.dir(rootProject.layout.projectDirectory.dir("clients")).withPropertyName("clients").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootProject.layout.projectDirectory.dir("deploy")).withPropertyName("deploy").withPathSensitivity(PathSensitivity.RELATIVE)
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
    systemProperty("ledger.hook.clients", rootProject.layout.projectDirectory.dir("clients").asFile.absolutePath)
    // The installers of deploy/ run for real in a test home folder.
    systemProperty("ledger.deploy.dir", rootProject.layout.projectDirectory.dir("deploy").asFile.absolutePath)
}

tasks.named<Test>("integrationTest") {
    // Thousands of small calls, each with a working folder, a key store and a clock of its own: four threads compute them.
    ConcurrentClasses.fixed(this, 4)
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
