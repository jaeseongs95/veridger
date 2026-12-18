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
    // veridger.mutation-tests where they apply); this one adds the checks of the root project.
    id("veridger.root-checks")
}

group = "org.veridger"
version = "17.0.2"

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
    outputDir = layout.buildDirectory.dir("reports/dependency-license").get().asFile.absolutePath
    // The test platform is test code that no release artifact holds, so its libraries are not those of the product.
    projects = arrayOf(project) + subprojects.filter { it.path != ":ledger-test-platform" }.toTypedArray()
    configurations = arrayOf("runtimeClasspath")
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
        // The sources and the tests of the root module are named file by file, so the two sets share no file and no exclusion
        // is needed to keep them apart (the build scripts and the helper Python scripts are the sources, their unit tests are the tests).
        property("sonar.sources", "build.gradle.kts,settings.gradle.kts,.github/scripts/sonar_badges.py,.github/scripts/release_notes_links.py,.github/scripts/commit_hygiene.py,.github/scripts/sonar_quality_criteria.py")
        property("sonar.tests", ".github/scripts/test_sonar_badges.py,.github/scripts/test_release_notes_links.py,.github/scripts/test_commit_hygiene.py,.github/scripts/test_sonar_quality_criteria.py")
        property("sonar.python.version", providers.fileContents(layout.projectDirectory.file(".python-version")).asText.get().trim())
        property("sonar.python.coverage.reportPaths", layout.buildDirectory.file("reports/coverage/sonar-badges.xml").get().asFile.absolutePath)
        providers.gradleProperty("sonar.token-file").orNull?.let { path ->
            val tokenFile = file(path)
            require(tokenFile.isFile) { "sonar.token-file does not exist: $path" }
            val token = tokenFile.readText(Charsets.UTF_8).lineSequence().firstOrNull()?.trim().orEmpty()
            require(token.isNotEmpty()) { "sonar.token-file is empty: $path" }
            property("sonar.token", token)
        }
    }
}

// The test platform is test code: its classes are not product code that the coverage counts.
val javaSourceSubprojects = subprojects.filter { it.file("src/main/java").isDirectory && it.path != ":ledger-test-platform" }
val jacocoAggregateReport = tasks.register<JacocoReport>("jacocoAggregateReport") {
    group = "verification"
    description = "Generates an aggregated JaCoCo XML coverage report across all subproject test suites (including serverTest and cross-module integration tests)."
    dependsOn(javaSourceSubprojects.map { it.tasks.matching { t -> t.name == "classes" } })
    mustRunAfter(subprojects.map { it.tasks.withType<Test>() })
    executionData.from(
        subprojects.map { it.layout.buildDirectory.asFileTree.matching { include("jacoco/*.exec") } },
        layout.buildDirectory.asFileTree.matching { include("jacoco-ci/**/*.exec") },
    )
    sourceDirectories.from(javaSourceSubprojects.map { it.layout.projectDirectory.dir("src/main/java") })
    classDirectories.from(javaSourceSubprojects.map { it.layout.buildDirectory.dir("classes/java/main") })
    reports {
        xml.required = true
        xml.outputLocation = aggregatedJacocoXml
        html.required = false
    }
}

tasks.matching { it.name in setOf("generateLicenseReport", "checkLicense", "checkLicensePreparation") }.configureEach {
    notCompatibleWithConfigurationCache("dependency-license-report 3.1.5 tasks retain Project references")
}
allprojects {
    tasks.matching { it.name in setOf("sonar", "sonarqube", "sonarResolver") }.configureEach {
        notCompatibleWithConfigurationCache("SonarQube token and classpath resolver must not be serialized into the configuration cache")
    }
}
tasks.matching { it.name in setOf("sonar", "sonarqube") }.configureEach {
    dependsOn(subprojects.map { it.tasks.matching { t -> t.name in setOf("classes", "testClasses") } })
}

tasks.named("check") {
    dependsOn("spotlessCheck")
    // the tests of the convention plugins (an included build, which the check of this build does not reach by itself)
    dependsOn(gradle.includedBuild("build-logic").task(":check"))
}
