// The light client of the client hook: the program a host starts for every tool call, `java -jar ledger-client-hook.jar
// <claude|codex|antigravity>` (and `host-key <server>`, `connect <server-url>`, `mcp`, `stop`). It carries the call to the resident hook program
// (module ledger-client-resident, a Spring Boot application) over the loopback and prints what that answers. It starts the resident
// program when there is none. Only java.base, ledger-files, and JNA (for Windows process/SID boundaries) are loaded:
// no Spring, no Jackson, no logging library. The shared wire format, the state folder and its files live in
// this module because both programs read and write them; the resident program depends on this module. So does the CLI, for the rule
// of the addresses that a program of the client side connects to (WebAddress).
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
    // The process tests hold the launcher to the real budget of a host call and the wait for a replaced program: they run alone
    // (TimedProcessTestsPlugin).
    id("veridger.timed-process-tests")
}

dependencies {
    // Owner-only POSIX/ACL protection of the state folder and its files, shared with the server, the CLI and the key store.
    implementation(project(":ledger-files"))
    implementation(libs.jna)

    // The tests by size, each suite with what it needs:
    //  - src/test (small): the wire format, the state folder, the address file, the deadlines and the owner-only files on plain values
    //    and temporary folders;
    //  - src/integrationTest: the client and the budget of a host call against a loopback server of the test, on the clock of the test;
    //  - src/processTest: the launcher, the replacement and the detachment of the resident program, with stub programs started as
    //    processes, and the isolated processes of Windows;
    //  - src/repositoryScanTest: the architecture rules of the sources.
    for (suite in listOf("testImplementation", "integrationTestImplementation", "processTestImplementation",
        "repositoryScanTestImplementation")) {
        // The shared architecture and source rules (package org.veridger.testing) of the test platform.
        suite(project(":ledger-test-platform"))
        // The child JVM and contract vector fixtures.
        suite(testFixtures(project(":ledger-attestation")))
        suite(testFixtures(project(":ledger-files")))
    }
    repositoryScanTestImplementation(libs.archunit)
}

tasks.withType<JavaCompile>().configureEach {
    // The client starts once per host call: a string concatenation or a lambda in its path costs an invokedynamic bootstrap
    // (tens of milliseconds of a cold JVM), so the concatenation is compiled to StringBuilder calls.
    options.compilerArgs.add("-XDstringConcat=inline")
}

val clientJarName = "ledger-client-hook.jar"

// The one runnable jar of the client: its classes and the classes of ledger-files, merged (no Spring Boot launcher, which would
// load more than the client needs). The plugin manifests of the three hosts call lib/ledger-client-hook.jar.
val clientJar = tasks.register<Jar>("clientJar") {
    group = "build"
    description = "Builds the runnable light client jar $clientJarName."
    archiveFileName = clientJarName
    destinationDirectory = layout.buildDirectory.dir("client-jar")
    manifest {
        attributes(
            "Main-Class" to "org.veridger.hookclient.Main",
            // Allows JNA native library loading (WindowsIsolatedProcess / WindowsAccountNames) without JVM stderr warnings (JEP 472).
            "Enable-Native-Access" to "ALL-UNNAMED",
        )
    }
    from(sourceSets.main.get().output)
    from(configurations.runtimeClasspath.map { classpath -> classpath.map { if (it.isDirectory) it else zipTree(it) } }) {
        exclude("META-INF/MANIFEST.MF", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class")
    }
    // the jars of the runtime classpath are built before they are unpacked
    dependsOn(configurations.runtimeClasspath)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
tasks.assemble { dependsOn(clientJar) }

// The helpers of the small tests (the fake ticker, the views of the file system) are used by the other suites too.
for (suite in listOf("integrationTest", "processTest", "repositoryScanTest")) {
    sourceSets.named(suite) {
        compileClasspath += sourceSets.test.get().output
        runtimeClasspath += sourceSets.test.get().output
    }
}

tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.named<Test>("processTest") {
    // Concurrent NTFS replacement tests need steady CPU scheduling without sibling fork contention.
    maxParallelForks = 1
}

// The jar for the modules that stage or start it (the hook module, the server and system tests): a configuration, so that no
// module reaches into this one's tasks.
val hookClientJar = configurations.create("hookClientJar") {
    isCanBeConsumed = true
    isCanBeResolved = false
}
artifacts {
    add("hookClientJar", clientJar)
}
