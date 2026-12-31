import org.veridger.gradle.ConcurrentClasses

// File-only JUnit 5 / JUnit Platform test client adapter: writes Veridger test manifest v3 (NDJSON) and result files
// with zero network calls and zero runtime dependencies outside the user's test classpath.
// It is built for Java 25, as every module of the repository is.
plugins {
    id("veridger.java-module")
}

dependencies {
    compileOnly("org.junit.platform:junit-platform-launcher")

    // The tests by size: src/test (small) runs the listener and the discovery in the JVM of the test on temporary folders;
    // src/repositoryScanTest reads the adapters of the other languages and their documents in the repository, and runs the
    // regression suite of the JavaScript adapter when a JavaScript runtime is there.
    for (suite in listOf("testImplementation", "repositoryScanTestImplementation")) {
        suite("org.junit.platform:junit-platform-launcher")
        suite("org.junit.jupiter:junit-jupiter")
        suite(project(":ledger-domain"))
        suite(project(":ledger-test-format"))
        suite(project(":ledger-attestation"))
        // The shared architecture and source rules (package org.veridger.testing) of the test platform.
        suite(project(":ledger-test-platform"))
        suite(testFixtures(project(":ledger-files")))
    }
    repositoryScanTestImplementation(libs.archunit)
    repositoryScanTestImplementation(testFixtures(project(":ledger-attestation")))
    // src/processTest starts JVMs of its own whose JUnit Platform launcher finds the listener through the service loader, and
    // runs the Maven wrappers on outputs that are links.
    processTestImplementation("org.junit.platform:junit-platform-launcher")
    processTestImplementation(project(":ledger-test-platform"))
    processTestImplementation(testFixtures(project(":ledger-attestation")))
    // The contract vectors that every producer of a manifest shares are read as JSON.
    testImplementation("tools.jackson.core:jackson-databind")
    processTestImplementation("tools.jackson.core:jackson-databind")
}

// The shared contract vectors of the manifest (adapters/contract) are test resources: the JavaScript and pytest adapters read
// the same file from the repository.
sourceSets.named("test") {
    resources.srcDir(rootDir.resolve("adapters/contract"))
}

tasks.jar {
    archiveFileName = "ledger-test-adapter.jar"
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    // the jar is handed out on its own (Maven, the SDK), so it carries the license that it is under
    from(rootDir.resolve("LICENSE")) {
        into("META-INF")
    }
}

// The listener takes VERIDGER_* settings from the environment too. Those of the run around this build are not those of the
// listeners that the tests run, in the test JVM or in a process that it starts.
tasks.withType<Test>().configureEach {
    setEnvironment(environment.filterKeys { !it.startsWith("VERIDGER_", ignoreCase = true) })
}

tasks.test {
    useJUnitPlatform {
        excludeTags("veridger-fixture")
    }
    // The tests that resolve the sources of this module use the repository root as the project root.
    systemProperty("veridger.repo.root", rootDir.absolutePath)
}

tasks.named<Test>("repositoryScanTest") {
    systemProperty("veridger.repo.root", rootDir.absolutePath)
    inputs.files(fileTree(rootDir) {
        include("adapters/**", "gradle.properties", "docs/test-adapters.md", "docs/test-adapters.ko.md",
            // the scripts of the workflows and the release notes that their tests read
            ".github/scripts/*.py", "docs/release-notes/*.md")
        exclude("**/__pycache__/**", "**/*.pyc", "**/build/**")
    }).withPropertyName("adapterTrees").withPathSensitivity(PathSensitivity.RELATIVE)
    // The tests of the JavaScript and the pytest adapter, and those of the Python scripts of the workflows, run with an adapter and leave their files for the ledger next to
    // the joined ones of the Java tests.
    val ledgerFiles = rootDir.resolve("build/veridger")
    systemProperty("veridger.ledger.files", ledgerFiles.path)
    outputs.files(listOf("js", "python", "scripts").flatMap { suite -> listOf("manifest", "results").map { ledgerFiles.resolve("$suite-$it.ndjson") } })
        .withPropertyName("ledgerFiles")
}

// A real Maven for src/processTest: its distribution, and an offline Maven repository with the plugins of the profiles of
// adapters/maven and all they need. Both are configurations of their own that no classpath extends, and the verification metadata
// holds the checksum of every file. One configuration holds one version of a module, so each further version goes to the next one.
val mavenDistribution = configurations.register("mavenDistribution") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies.addProvider(mavenDistribution.name, libs.maven.distribution.map { "$it:bin@zip" })
val mavenRepositoryModules = listOf(libs.maven.surefire.plugin, libs.maven.surefire.junit.platform, libs.maven.exec.plugin)
    .map { it.get().toString() } +
    providers.fileContents(layout.projectDirectory.file("maven-test-repository.txt")).asText.get().lines()
        .filter { it.isNotBlank() && !it.startsWith("#") }
// the files of a module, each as the dependency that brings it: its jar and its POM, or the POM alone
fun filesOf(module: String) = if (module.endsWith("@pom")) listOf(module) else listOf("$module@jar", "$module@pom")
// file name -> its path in the layout of a Maven repository
val mavenRepositoryPaths = mutableMapOf<String, String>()
for (notation in mavenRepositoryModules.flatMap { filesOf(it) }) {
    val (group, artifact, version, type) = notation.split(":", "@")
    val file = "$artifact-$version.$type"
    check(mavenRepositoryPaths.put(file, "${group.replace('.', '/')}/$artifact/$version/$file") == null) {
        "two files of the Maven repository are named $file"
    }
}
// The list is read while the project is configured, because the number of the configurations follows from it.
val mavenRepositoryConfigurations = mavenRepositoryModules.groupBy { it.substringBeforeLast(":") }.values
    .flatMap { versions -> versions.withIndex() }.groupBy({ it.index }, { it.value }).map { (index, modules) ->
        configurations.register("mavenRepository$index") {
            isCanBeConsumed = false
            isTransitive = false
            modules.flatMap { filesOf(it) }.forEach { dependencies.add(project.dependencies.create(it)) }
        }
    }
val unpackMaven = tasks.register<Sync>("unpackMaven") {
    description = "Unpacks the Maven distribution that the process tests run."
    from(mavenDistribution.map { it.incoming.files.elements.map { zips -> zips.map { zip -> zipTree(zip) } } })
    into(layout.buildDirectory.dir("maven/distribution"))
}
val layOutMavenRepository = tasks.register<Sync>("layOutMavenRepository") {
    description = "Lays out the offline Maven repository of the process tests."
    val paths = mavenRepositoryPaths.toMap()
    inputs.property("paths", paths)
    from(mavenRepositoryConfigurations)
    into(layout.buildDirectory.dir("maven/repository"))
    eachFile { path = paths.getValue(name) }
}

// src/processTest runs the Gradle scripts of the adapter (adapters/gradle) in a real Gradle build of a fixture project: a child
// process of the Gradle installation of this build, offline, with the packaged adapter and the JUnit jars of the test JVM. It
// also runs the Maven wrappers (adapters/maven) with a stand-in for Maven, and the wrappers and the profiles with a real Maven,
// offline as well. The scripts under test are inputs.
// The tests wait for the builds that they start, each in a temporary folder of its own; the builds share one Gradle user home. One
// class holds most of that time, so its tests run at the same time (it says so itself), beside the other classes: three threads
// of one test JVM take them from one queue. Each build is up to three JVMs, so more threads would crowd a small machine.
tasks.named<Test>("processTest") {
    ConcurrentClasses.fixed(this, 3)
    useJUnitPlatform {
        excludeTags("veridger-fixture")
    }
    val adapterJar = tasks.jar.flatMap { it.archiveFile }
    inputs.file(adapterJar).withPropertyName("adapterJar").withPathSensitivity(PathSensitivity.NONE)
    inputs.files(rootDir.resolve("adapters/gradle")).withPropertyName("gradleScripts")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(rootDir.resolve("adapters/maven")).withPropertyName("mavenWrappers")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(rootDir.resolve("adapters/contract")).withPropertyName("contractVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // the classes of build-logic, whose task veridgerSend a fixture project uses; they are compiled before any script of this build
    val buildLogic = rootDir.resolve("build-logic/build/classes/java/main")
    inputs.files(buildLogic).withPropertyName("buildLogic").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(unpackMaven).withPropertyName("mavenDistribution").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(layOutMavenRepository).withPropertyName("mavenRepository").withPathSensitivity(PathSensitivity.RELATIVE)
    val mavenHome = layout.buildDirectory.dir("maven/distribution/apache-maven-${libs.versions.maven.get()}").get().asFile.absolutePath
    val mavenRepository = layout.buildDirectory.dir("maven/repository").get().asFile.absolutePath
    val gradleHome = gradle.gradleHomeDir!!.absolutePath
    val gradleUserHome = layout.buildDirectory.dir("gradle-user-home").get().asFile.absolutePath
    val repositoryRoot = rootDir.absolutePath
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dveridger.adapter.jar=" + adapterJar.get().asFile.absolutePath, "-Dveridger.gradle.home=$gradleHome",
            "-Dveridger.gradle.user.home=$gradleUserHome", "-Dveridger.build.logic=$buildLogic",
            "-Dveridger.maven.home=$mavenHome", "-Dveridger.maven.repository=$mavenRepository", "-Dveridger.repo.root=$repositoryRoot")
    })
}
