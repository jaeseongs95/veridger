import org.veridger.gradle.JarPathProperty

plugins {
    id("veridger.mutation-tests")
    // the tests use the test PostgreSQL instance
    id("veridger.database-tests")
    // Spring Boot Gradle plugin: bootJar builds the one executable jar (java -jar ledger-cli.jar); version managed at the root.
    id("org.springframework.boot")
}

dependencies {
    // The two sides, one of which runs a command line: the commands of the client reach the server over HTTP, the ones of the server work
    // on its database and its files. The jar holds both until 19.0.0, when the server side leaves it.
    implementation(project(":ledger-client-commands"))
    implementation(project(":ledger-server-tool"))
    // the time zone of the JVM (JvmZone)
    implementation(project(":ledger-database"))

    // The tests of the whole program: src/test (small: the help, the messages of both sides, the readers of the repository files),
    // src/integrationTest (the command lines on the application of the side that has the command, some on the test PostgreSQL instance),
    // src/processTest (the entry point in a child JVM) and src/repositoryScanTest (the architecture rules of the modules of the program,
    // and the rules of the documents, the workflows and the sources of the repository).
    for (suite in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
        suite(testFixtures(project(":ledger-command-line")))
        suite(testFixtures(project(":ledger-attestation")))
        suite(testFixtures(project(":ledger-files")))
        suite(testFixtures(project(":ledger-domain")))
        suite("org.springframework.boot:spring-boot-starter-test")
    }
    integrationTestImplementation(testFixtures(project(":ledger-client-commands")))
    integrationTestImplementation(testFixtures(project(":ledger-server-tool")))
    integrationTestImplementation("tools.jackson.core:jackson-databind")
    // which command lines the resident program runs
    integrationTestImplementation(project(":ledger-hook-client"))
    processTestImplementation(project(":ledger-hook-client"))
    // the documents and the rules of the modules are compared with the code of these
    for (module in listOf(":ledger-application", ":ledger-attestation", ":ledger-release", ":ledger-seed", ":ledger-test-adapter",
        ":ledger-test-format")) {
        repositoryScanTestImplementation(project(module))
    }
    // ArchUnit 1.5.1: see gradle/libs.versions.toml
    repositoryScanTestImplementation(libs.archunit)
}

// The start of the jar: the light client of the hook, which has the resident program run the commands of the client side, and the
// one class before it, which hands every other command line to the launcher of Spring Boot. They lie outside BOOT-INF, so they run
// without Spring.
val start = sourceSets.create("start")
val hookClientJar = configurations.create("hookClientJar") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val residentJar = configurations.create("residentJar") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val bootLoader = configurations.create("bootLoader") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    add(bootLoader.name, platform(libs.spring.boot.bom))
    add(bootLoader.name, "org.springframework.boot:spring-boot-loader")
    add(start.implementationConfigurationName, project(":ledger-hook-client"))
    add(hookClientJar.name, project(mapOf("path" to ":ledger-hook-client", "configuration" to "hookClientJar")))
    add(residentJar.name, project(mapOf("path" to ":ledger-client-resident", "configuration" to "residentJar")))
}

tasks.bootJar {
    archiveFileName = "ledger-cli.jar"
    from(start.output)
    // bootJar puts the launcher into the jar only while the launcher is its Main-Class: the same files, as the plugin takes them
    from(zipTree(bootLoader.elements.map { it.single() })) {
        include("org/**/*.class", "META-INF/services/**")
    }
    from(zipTree(hookClientJar.elements.map { it.single() })) {
        exclude("META-INF/**")
    }
    // the program that is started where the hook has not started one, as the hook ships it
    from(residentJar)
    // On Windows this program resolves well-known account SIDs via JNA in WindowsAccountNames (ledger-files). Java 25
    // restricts native access unless enabled, so the executable jar declares Enable-Native-Access in its manifest (JEP 472)
    // to avoid stderr warnings when launched with `java -jar`.
    manifest {
        attributes("Enable-Native-Access" to "ALL-UNNAMED", "Main-Class" to "org.veridger.cli.start.Start")
    }
}

// The jar for the tests of another module that run the program.
val programJar = configurations.consumable("programJar")
artifacts.add(programJar.name, tasks.bootJar)

// The helpers of the small tests (the messages, the readers of the repository files) are used by the other suites too.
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

// The tests that read the repository get its root passed in, never guessed. The files each suite reads are its inputs, so a
// change of one of them runs that suite again and a change of any other file does not. The repository scan reads the documents,
// the workflows, the scripts and the sources of every module by design; the integration and process tests read a few named files.
// The web-less check (CLI-002) reads the built jar.
val programJarFile = tasks.bootJar.flatMap { it.archiveFile }
val repositoryRoot = rootProject.layout.projectDirectory
val repositoryFiles = mapOf(
    "repositoryScanTest" to listOf("README*.md", "docs/**/*.md", "clients/**", "settings.gradle.kts", "build.gradle.kts",
        "ledger-*/src/main/java/**/*.java", "ledger-*/src/testFixtures/java/**/*.java", "ledger-seed/src/main/resources/**", "ledger-database/src/main/resources/**",
        "ledger-cli/src/main/resources/**", "ledger-command-line/src/main/resources/**",
        "ledger-client-commands/src/main/resources/**", "ledger-server-tool/src/main/resources/**",
        "deploy/*", "ledger-*/build.gradle.kts", "ledger-*/src/test*/java/**/*.java", "ledger-*/src/*Test/java/**/*.java",
        "bin/**", "web/**", "mcp/**", "sql/**", "tests/**", ".github/**", "gradle/**", "gradlew*", "adapters/**"),
)
for ((suite, files) in repositoryFiles) {
    tasks.named<Test>(suite) {
        systemProperty("ledger.docs.root", repositoryRoot.asFile.absolutePath)
        inputs.files(rootProject.fileTree(repositoryRoot) { include(files) })
            .withPropertyName("repositoryFiles").withPathSensitivity(PathSensitivity.RELATIVE)
    }
}
// The process tests run the built jar, and beside it the two jars of the hook, whose resident program it carries.
evaluationDependsOn(":ledger-client-resident")
val hookRuntime = project(":ledger-client-resident").tasks.named<Copy>("stageHookRuntime")
tasks.named<Test>("processTest") {
    inputs.file(programJarFile).withPropertyName("programJar")
    inputs.files(hookRuntime).withPropertyName("hookRuntime")
    val jar = programJarFile
    val hookJar = project(":ledger-client-resident").layout.buildDirectory.file("hook-runtime/ledger-client-hook.jar")
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dledger.test.cli-jar=${jar.get().asFile.absolutePath}", "-Dledger.test.hook-jar=${hookJar.get().asFile.absolutePath}")
    })
}
// The jar of the server side, which has the same commands.
val serverToolJar = configurations.dependencyScope("serverToolJar")
val serverToolJarFiles = configurations.resolvable("serverToolJarFiles") { extendsFrom(serverToolJar.get()) }
dependencies {
    serverToolJar(project(path = ":ledger-server-tool", configuration = "programJar"))
}
tasks.named<Test>("processTest") {
    jvmArgumentProviders.add(objects.newInstance<JarPathProperty>().apply {
        jars.from(serverToolJarFiles)
        propertyName = "ledger.test.server-tool-jar"
        filePrefix = "ledger-server-tool"
    })
}
tasks.named<Test>("integrationTest") {
    inputs.file(programJarFile).withPropertyName("programJar")
    val jar = programJarFile
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dledger.test.cli-jar=${jar.get().asFile.absolutePath}") })
}
