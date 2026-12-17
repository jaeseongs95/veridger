// The light client of the client hook: the program a host starts for every tool call, `java -jar ledger-client-hook.jar
// <claude|codex|antigravity>` (and `host-key <server>`, `stop`). It carries the call to the resident hook program
// (module ledger-client-hook, a Spring Boot application) over the loopback and prints what that answers. It starts the resident
// program when there is none. Only java.base, ledger-files, and JNA (for Windows process/SID boundaries) are loaded:
// no Spring, no Jackson, no logging library. The shared wire format, the state folder and the address file live in
// this module because both programs read and write them; the resident program depends on this module.
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
}

dependencies {
    // Owner-only POSIX/ACL protection of the state folder and its files, shared with the server, the CLI and the key store.
    implementation(project(":ledger-files"))
    implementation(libs.jna)

    testImplementation(libs.archunit)
    // The shared architecture and source rules (package org.veridger.testing) of the test platform.
    testImplementation(project(":ledger-test-platform"))
    // The child JVM and contract vector fixtures.
    testImplementation(testFixtures(project(":ledger-attestation")))
    testImplementation(testFixtures(project(":ledger-files")))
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

tasks.test {
    // Subprocess budget and concurrent NTFS replacement tests need steady CPU scheduling without sibling fork contention.
    maxParallelForks = 1
    jvmArgs("--enable-native-access=ALL-UNNAMED")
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
