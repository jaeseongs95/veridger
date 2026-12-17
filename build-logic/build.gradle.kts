plugins {
    `java-gradle-plugin`
}

// The build runs on JDK 25 (the toolchain of the modules); the plugin classes are compiled for the JVM of the Gradle daemon.
tasks.withType<JavaCompile>().configureEach {
    options.release = 25
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

dependencies {
    // Compile-time only: the plugins configure the extensions of PIT and SonarQube, whose classes the root build already puts on
    // the build script classpath (plugins { ... apply false }). Taking them at run time from there keeps one copy of each plugin.
    compileOnly(libs.pitest.gradle.plugin)
    compileOnly(libs.sonarqube.gradle.plugin)
}

gradlePlugin {
    plugins {
        create("javaModule") {
            id = "veridger.java-module"
            implementationClass = "org.veridger.gradle.JavaModulePlugin"
        }
        create("databaseTests") {
            id = "veridger.database-tests"
            implementationClass = "org.veridger.gradle.DatabaseTestsPlugin"
        }
        create("mutationTests") {
            id = "veridger.mutation-tests"
            implementationClass = "org.veridger.gradle.MutationTestsPlugin"
        }
        create("rootChecks") {
            id = "veridger.root-checks"
            implementationClass = "org.veridger.gradle.RootChecksPlugin"
        }
    }
}
