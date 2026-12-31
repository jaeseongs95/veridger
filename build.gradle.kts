import com.github.jk1.license.filter.DependencyFilter
import com.github.jk1.license.filter.LicenseBundleNormalizer
import com.github.jk1.license.render.InventoryMarkdownReportRenderer
import com.github.jk1.license.render.JsonReportRenderer
import com.github.jk1.license.render.ReportRenderer

buildscript {
    dependencies {
        constraints {
            // Overrides the transitive baseline (3.16.0) brought by spring-boot-buildpack-platform to the patched 3.18.0 release.
            classpath("org.apache.commons:commons-lang3:3.18.0")
        }
        // Jackson 3 of the build tools (the Spring Boot plugin reads TOML and JSON with it) at the version of the modules.
        classpath(platform(libs.jackson.bom))
    }
}

plugins {
    base
    jacoco
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spotless)
    alias(libs.plugins.license.report)
    alias(libs.plugins.sonarqube)
    alias(libs.plugins.pitest) apply false
    // The convention plugins of build-logic: every module names veridger.java-module (and veridger.database-tests or
    // veridger.mutation-tests where they apply); these add the checks of the root project and the task veridgerSend.
    id("veridger.root-checks")
    id("veridger.send")
}

group = "org.veridger"

spotless {
    java {
        target("*/src/**/*.java")
        licenseHeader("// SPDX-License-Identifier: AGPL-3.0-or-later\n\n", "package ")
    }
    format("windowsBatch") {
        target("deploy/*.cmd")
        lineEndings = com.diffplug.spotless.LineEnding.WINDOWS
    }
}

licenseReport {
    // the libraries of every module that the product ships (RootChecksPlugin)
    projects = arrayOf(project)
    configurations = arrayOf("productRuntime")
    renderers = arrayOf<ReportRenderer>(JsonReportRenderer("index.json", false), InventoryMarkdownReportRenderer())
    filters = arrayOf<DependencyFilter>(LicenseBundleNormalizer())
    allowedLicensesFile = layout.projectDirectory.file("docs/allowed-licenses.json").asFile
}

val aggregatedJacocoXml = layout.buildDirectory.file("reports/jacoco/jacocoAggregateReport/jacocoAggregateReport.xml")

sonar {
    properties {
        property("sonar.projectKey", "veridger")
        property("sonar.projectName", "veridger")
        providers.environmentVariable("SONAR_HOST_URL").orNull?.trim()?.takeIf { it.isNotEmpty() }?.let {
            property("sonar.host.url", it)
        }
        property("sonar.verbose", "false")
        property("sonar.log.level", "INFO")
        // Refresh line attribution from the checkout even when SonarQube can reuse an earlier analysis.
        property("sonar.scm.forceReloadAll", "true")
        // The sources and the tests of the root module are named file by file, so the two sets share no file and need no exclusion.
        // The build scripts and the helper Python scripts are the sources; their unit tests are the tests.
        property("sonar.sources", "build.gradle.kts,settings.gradle.kts,.github/scripts/sonar_badges.py,.github/scripts/release_notes_links.py,.github/scripts/commit_hygiene.py,.github/scripts/sonar_quality_criteria.py")
        property("sonar.tests", ".github/scripts/test_sonar_badges.py,.github/scripts/test_release_notes_links.py,.github/scripts/test_commit_hygiene.py,.github/scripts/test_sonar_quality_criteria.py,.github/scripts/ledger_cases.py")
        property("sonar.python.version", providers.fileContents(layout.projectDirectory.file(".python-version")).asText.get().trim())
        property("sonar.python.coverage.reportPaths", "build/reports/coverage/sonar-badges.xml")
        providers.gradleProperty("sonar.token-file").orNull?.let { path ->
            val tokenFile = file(path)
            require(tokenFile.isFile) { "sonar.token-file does not exist: $path" }
            val token = tokenFile.readText(Charsets.UTF_8).lineSequence().firstOrNull()?.trim().orEmpty()
            require(token.isNotEmpty()) { "sonar.token-file is empty: $path" }
            property("sonar.token", token)
        }
    }
}

// What the last run of the tests of each module left. A report reads these files as they are: it runs after the tests of the same
// build and starts none, so the files are taken out of the configuration without the tasks that write them.
val testResults = configurations.named("testResults")
val productRuntime = configurations.named("productRuntime")
val testResultFiles = files(provider { testResults.get().files }).asFileTree
val jacocoAggregateReport = tasks.register<JacocoReport>("jacocoAggregateReport") {
    group = "verification"
    description = "Generates an aggregated JaCoCo XML coverage report across all subproject test suites (including cross-module integration tests)."
    mustRunAfter(testResults)
    executionData.from(
        testResultFiles.matching { include("*.exec") },
        layout.buildDirectory.asFileTree.matching { include("jacoco-ci/**/*.exec") },
    )
    // the modules that productRuntime names; the folder of a module has its name
    sourceDirectories.from(productRuntime.get().dependencies.map { "${it.name}/src/main/java" })
    classDirectories.from(productRuntime.map { runtime ->
        runtime.incoming.artifactView {
            componentFilter { it is ProjectComponentIdentifier }
            attributes { attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.CLASSES)) }
        }.files
    })
    reports {
        xml.required = true
        xml.outputLocation = aggregatedJacocoXml
        html.required = false
    }
}

// The files of all test tasks for the ledger as one list and one file of results. The list is read from the compiled tests, so it is
// complete whichever tests ran; the results are those that the last run of each task left. The task veridgerSend takes them on.
val testAdapter = configurations.register("testAdapter") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies { testAdapter(project(":ledger-test-adapter")) }
fun JavaExec.joinVeridgerFiles(mode: String, parts: FileCollection) {
    group = "verification"
    val out = layout.buildDirectory.file("veridger/java-$mode.ndjson")
    classpath(testAdapter)
    mainClass = "org.veridger.adapter.junit5.VeridgerNdjsonMerger"
    inputs.files(parts).withPropertyName("parts")
    outputs.file(out)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("--mode=$mode", "--out=${out.get()}", "--tool=veridger-gradle-adapter") + parts.files.filter { it.isFile }.map { it.path }
    })
}
tasks.register<JavaExec>("veridgerTestList") {
    description = "Writes the list of the Java tests of all modules and their test cases to build/veridger/java-manifest.ndjson."
    // what the discovery of each test task wrote: a run of the tests does not touch these files
    // and the ones of build-logic, whose files no configuration of this build holds
    joinVeridgerFiles("manifest", files(configurations.named("testLists"), files("build-logic/build/veridger/discover/test.ndjson")
        .builtBy(gradle.includedBuild("build-logic").task(":testDiscovery"))))
}
tasks.register<JavaExec>("veridgerTestResults") {
    description = "Joins the results of the Java tests that ran into build/veridger/java-results.ndjson."
    mustRunAfter(testResults)
    joinVeridgerFiles("results", testResultFiles.matching { include("results.ndjson") } +
        files("build-logic/build/veridger/results.ndjson"))
}

tasks.matching { it.name in setOf("generateLicenseReport", "checkLicense", "checkLicensePreparation") }.configureEach {
    notCompatibleWithConfigurationCache("dependency-license-report 3.1.5 tasks retain Project references")
}
tasks.matching { it.name in setOf("sonar", "sonarqube", "sonarResolver") }.configureEach {
    notCompatibleWithConfigurationCache("SonarQube token and classpath resolver must not be serialized into the configuration cache")
}
tasks.matching { it.name in setOf("sonar", "sonarqube") }.configureEach {
    // a build that makes the coverage report too analyses the report that it made
    mustRunAfter(jacocoAggregateReport)
    dependsOn(childProjects.keys.flatMap { listOf(":$it:classes", ":$it:testClasses") })
}

tasks.register<org.veridger.gradle.VerifyTestCases>("verifyBuildLogicTestCases") {
    group = "verification"
    description = "Fails when a test of build-logic that ran names no test case of the ledger."
    manifests.from("build-logic/build/veridger/manifest.ndjson")
    dependsOn(listOf(":test", ":joinTestFiles").map { gradle.includedBuild("build-logic").task(it) })
}
tasks.named("check") {
    dependsOn("spotlessCheck")
    // the tests of the convention plugins (an included build, which the check of this build does not reach by itself)
    dependsOn(gradle.includedBuild("build-logic").task(":check"), "verifyBuildLogicTestCases")
}
