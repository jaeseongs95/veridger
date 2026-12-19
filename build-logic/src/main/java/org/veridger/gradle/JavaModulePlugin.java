// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.List;
import java.util.Map;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.MinimalExternalModuleDependency;
import org.gradle.api.artifacts.VersionCatalog;
import org.gradle.api.artifacts.VersionCatalogsExtension;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.artifacts.result.ResolvedDependencyResult;
import org.gradle.api.file.RegularFile;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.logging.TestExceptionFormat;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.testing.jacoco.tasks.JacocoReport;
import org.sonarqube.gradle.SonarExtension;

/**
 * What every module of the repository shares: Java 25 with -Werror, the BOMs and the patched versions, JUnit, JaCoCo, the limits of the
 * test JVMs that a machine may pass, and the dependency checks of the module wired to its {@code check}. A module script names the
 * plugin ({@code id("veridger.java-module")}); nothing is pushed into a module from the root script.
 */
public class JavaModulePlugin implements Plugin<Project> {

    static final String AGGREGATED_JACOCO_XML = "reports/jacoco/jacocoAggregateReport/jacocoAggregateReport.xml";

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("java-library");
        project.getPluginManager().apply("jacoco");

        Project root = project.getRootProject();
        project.setGroup("org.veridger");
        project.setVersion(root.getVersion());
        VersionCatalog libs = project.getExtensions().getByType(VersionCatalogsExtension.class).named("libs");

        // The summary of the test times (the root project's testTimeSummary) reads the results once the tests of the build ran.
        root.getTasks().withType(TestTimeSummary.class).configureEach(summary -> summary.mustRunAfter(project.getTasks().withType(Test.class)));

        project.getTasks().withType(JacocoReport.class).configureEach(report -> {
            report.mustRunAfter(project.getTasks().withType(Test.class));
            report.getExecutionData().from(project.getLayout().getBuildDirectory().getAsFileTree().matching(p -> p.include("jacoco/*.exec")));
            report.getReports().getXml().getRequired().set(true);
            report.getReports().getHtml().getRequired().set(false);
        });

        if (project.file("src/main/java").isDirectory()) {
            Provider<RegularFile> aggregatedXml = root.getLayout().getBuildDirectory().file(AGGREGATED_JACOCO_XML);
            SonarExtension sonar = project.getExtensions().findByType(SonarExtension.class);
            if (sonar != null) {
                sonar.properties(properties -> properties.property("sonar.coverage.jacoco.xmlReportPaths",
                        aggregatedXml.get().getAsFile().getAbsolutePath()));
                if (project.getPath().equals(VerifyRuntimeClasspath.TEST_PLATFORM)) {
                    // test code: analysed as tests, not counted as product code that the tests must cover
                    sonar.properties(properties -> {
                        properties.property("sonar.sources", "");
                        properties.property("sonar.tests", project.getLayout().getProjectDirectory().dir("src").getAsFile()
                                .getAbsolutePath());
                    });
                }
            }
        }

        project.getExtensions().configure(JavaPluginExtension.class,
                java -> java.getToolchain().getLanguageVersion().set(JavaLanguageVersion.of(25)));

        String tomcat = version(libs, "tomcat");
        String logback = version(libs, "logback");
        String h2 = version(libs, "h2");
        String objenesis = version(libs, "objenesis");
        project.getConfigurations().configureEach(configuration -> configuration.getResolutionStrategy().eachDependency(details -> {
            String group = details.getRequested().getGroup();
            String name = details.getRequested().getName();
            if (group.equals("org.apache.tomcat.embed")
                    && List.of("tomcat-embed-core", "tomcat-embed-el", "tomcat-embed-websocket").contains(name)) {
                details.useVersion(tomcat);
            } else if (group.equals("ch.qos.logback") && List.of("logback-classic", "logback-core").contains(name)) {
                details.useVersion(logback);
            } else if (group.equals("com.h2database") && name.equals("h2")) {
                details.useVersion(h2);
            } else if (group.equals("org.objenesis") && name.equals("objenesis")) {
                details.useVersion(objenesis);
            }
        }));

        // JSONAssert brings android-json, a copy of org.json that parses without a limit of depth and gets no fixed release; the
        // tests compare JSON with JsonPath instead, so no configuration resolves it.
        project.getConfigurations().configureEach(
                configuration -> configuration.exclude(Map.of("group", "org.skyscreamer", "module", "jsonassert")));

        DependencyHandler dependencies = project.getDependencies();
        List<String> patched = List.of("tomcat-embed-core", "tomcat-embed-el", "tomcat-embed-websocket", "logback-classic", "logback-core",
                "h2", "objenesis");
        // Every source set gets the same versions, not only the main one: a source set of its own (the database feature of the
        // test platform) does not inherit the dependencies of main and would otherwise compile against the Boot baseline.
        project.getExtensions().getByType(SourceSetContainer.class).configureEach(sourceSet -> {
            String implementation = sourceSet.getImplementationConfigurationName();
            // The Boot BOM pins every managed version; the Spring AI BOM is declared for the MCP modules.
            dependencies.add(implementation, dependencies.platform(library(libs, "spring-boot-bom")));
            dependencies.add(implementation, dependencies.platform(library(libs, "spring-ai-bom")));
            // Jackson 3.2.4, above the Boot BOM baseline (see libs.versions.toml).
            dependencies.add(implementation, dependencies.platform(library(libs, "jackson-bom")));
            patched.forEach(alias -> dependencies.getConstraints().add(implementation, coordinates(libs, alias)));
        });
        dependencies.getConstraints().add("testImplementation", coordinates(libs, "postgresql"));
        dependencies.add("testImplementation", "org.junit.jupiter:junit-jupiter");
        dependencies.add("testImplementation", "org.assertj:assertj-core");
        dependencies.add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher");
        project.getPluginManager().withPlugin("java-test-fixtures",
                _ -> dependencies.getConstraints().add("testFixturesImplementation", coordinates(libs, "postgresql")));
        // JSpecify (Apache-2.0, version from the Boot BOM) writes the nullness of the code down: @NullMarked on a package and
        // @Nullable where null is a value. The compiler and the IDE read the annotations; no jar of the product ships them.
        project.getExtensions().getByType(SourceSetContainer.class).configureEach(sourceSet -> {
            String compileOnly = sourceSet.getCompileOnlyConfigurationName();
            dependencies.add(compileOnly, dependencies.platform(library(libs, "spring-boot-bom")));
            dependencies.add(compileOnly, "org.jspecify:jspecify");
        });

        project.getTasks().withType(JavaCompile.class).configureEach(compile -> {
            compile.getOptions().getRelease().set(25);
            compile.getOptions().setEncoding("UTF-8");
            compile.getOptions().getCompilerArgs().addAll(List.of("-Werror", "-Xlint:all", "-parameters"));
        });

        project.getTasks().withType(Test.class).configureEach(test -> configureTest(project, test));

        registerSuites(project, libs);
        registerChecks(project);
    }

    /**
     * The test suites by size, next to the built-in test suite (small tests). Each is a source set of its own (src/&lt;suite&gt;/java) that
     * sees the main classes and the dependencies of the main code (the BOMs and patched versions with them) and adds the test libraries
     * of the built-in suite, with a test task of its own wired to check. Plain source sets, not JVM Test Suites: a JVM Test Suite adds
     * Gradle's own default JUnit Jupiter, whose metadata the dependency verification does not hold, next to the version of the Boot BOM.
     * The suites hold no test until a module's tests are moved into them; an empty suite costs nothing (NO-SOURCE).
     */
    private static void registerSuites(Project project, VersionCatalog libs) {
        SourceSetContainer sourceSets = project.getExtensions().getByType(SourceSetContainer.class);
        SourceSet main = sourceSets.getByName(SourceSet.MAIN_SOURCE_SET_NAME);
        DependencyHandler dependencies = project.getDependencies();
        List<TaskProvider<Test>> suiteTasks = new java.util.ArrayList<>();
        for (String name : TestSuites.NAMES) {
            // The main classes and resources come before the libraries, as in the built-in suite: a library that holds a resource of
            // the same name (an application.properties of a module the program builds on) does not hide the program's own.
            SourceSet suite = sourceSets.create(name, sourceSet -> {
                sourceSet.setCompileClasspath(main.getOutput()
                        .plus(project.getConfigurations().getByName(sourceSet.getCompileClasspathConfigurationName())));
                sourceSet.setRuntimeClasspath(sourceSet.getOutput().plus(main.getOutput())
                        .plus(project.getConfigurations().getByName(sourceSet.getRuntimeClasspathConfigurationName())));
            });
            project.getConfigurations().getByName(suite.getImplementationConfigurationName())
                    .extendsFrom(project.getConfigurations().getByName(main.getImplementationConfigurationName()));
            project.getConfigurations().getByName(suite.getRuntimeOnlyConfigurationName())
                    .extendsFrom(project.getConfigurations().getByName(main.getRuntimeOnlyConfigurationName()));
            dependencies.getConstraints().add(suite.getImplementationConfigurationName(), coordinates(libs, "postgresql"));
            dependencies.add(suite.getImplementationConfigurationName(), "org.junit.jupiter:junit-jupiter");
            dependencies.add(suite.getImplementationConfigurationName(), "org.assertj:assertj-core");
            dependencies.add(suite.getRuntimeOnlyConfigurationName(), "org.junit.platform:junit-platform-launcher");
            suiteTasks.add(project.getTasks().register(name, Test.class, test -> {
                test.setGroup("verification");
                test.setDescription("Runs the " + name + " suite.");
                test.setTestClassesDirs(suite.getOutput().getClassesDirs());
                test.setClasspath(suite.getRuntimeClasspath());
                test.shouldRunAfter(project.getTasks().named("test"));
            }));
        }
        project.getTasks().named("check", check -> check.dependsOn(suiteTasks));
    }

    /** The test JVMs of a process test task at the same time, unless -Pledger.test.forks says otherwise. */
    static final int PROCESS_FORKS = 2;

    private static void configureTest(Project project, Test test) {
        test.useJUnitPlatform();
        // All time is UTC: the JVM default zone is pinned for the tests as well.
        test.jvmArgs("-Duser.timezone=UTC", "-Dfile.encoding=UTF-8");
        // Optional limits of the test JVMs for machines with few resources. Without a property nothing is limited (Gradle defaults).
        // Pass them on the command line, e.g.
        // -Pledger.test.forks=1 -Pledger.test.dbParallel=1 -Pledger.test.maxHeapSize=1g -Pledger.test.activeProcessorCount=1
        // The process tests spend their time waiting for child processes (Windows PowerShell, cmd, sh, child JVMs), each in a sandbox of
        // its own test directory, so their classes run in two test JVMs at the same time; -Pledger.test.forks, read just below, sets
        // another number.
        if (test.getName().equals(TestSuites.PROCESS)) {
            test.setMaxParallelForks(PROCESS_FORKS);
        }
        BuildProperties.ledgerTestProperty(project, "ledger.test.forks")
                .ifPresent(value -> test.setMaxParallelForks(BuildProperties.positiveInt("ledger.test.forks", value)));
        BuildProperties.ledgerTestProperty(project, "ledger.test.maxHeapSize")
                .ifPresent(value -> test.setMaxHeapSize(BuildProperties.heapSize(value)));
        BuildProperties.ledgerTestProperty(project, "ledger.test.activeProcessorCount").ifPresent(value -> test.jvmArgs(
                "-XX:ActiveProcessorCount=" + BuildProperties.positiveInt("ledger.test.activeProcessorCount", value)));
        // The architecture and source rule tests read the sources and the build script of their module by a path relative to the
        // module (src/<source set>/java, build.gradle.kts): they are inputs, so a change that no class file shows (a comment, a build
        // switch) runs the tests again and a cached result is never reused for other sources. Those tests are the repositoryScanTest
        // suite; only in a module whose tests are not split by size yet (no src/repositoryScanTest) are they in the built-in suite.
        // Every other suite has the source text as no input, so a comment does not run it again.
        boolean readsTheSources = test.getName().equals(TestSuites.REPOSITORY_SCAN) || test.getName().equals("test")
                && !project.file("src/" + TestSuites.REPOSITORY_SCAN + "/java").isDirectory();
        // Small tests of a module whose tests are split by size run their classes at the same time in one JVM (JUnit Jupiter parallel
        // execution, one thread per processor); the methods of a class run one after the other. A test that changes state of the
        // JVM (a system property, a security provider, the standard streams) says so with @Isolated or @ResourceLock.
        if (test.getName().equals("test") && project.file("src/" + TestSuites.REPOSITORY_SCAN + "/java").isDirectory()) {
            test.systemProperty("junit.jupiter.execution.parallel.enabled", "true");
            test.systemProperty("junit.jupiter.execution.parallel.mode.default", "same_thread");
            test.systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "concurrent");
            test.systemProperty("junit.jupiter.execution.parallel.config.strategy", "dynamic");
        }
        if (readsTheSources) {
            test.getInputs().files(project.fileTree(project.getLayout().getProjectDirectory(),
                            tree -> tree.include("src/*/java/**", "build.gradle.kts")))
                    .withPropertyName("sourceScans").withPathSensitivity(PathSensitivity.RELATIVE);
        }
        test.testLogging(logging -> {
            logging.events("passed", "failed", "skipped");
            logging.setShowStandardStreams(false);
            logging.setExceptionFormat(TestExceptionFormat.FULL);
        });
    }

    /** One check of each kind per module, wired to the check of the module: `./gradlew check` runs them for every module. */
    private static void registerChecks(Project project) {
        String projectName = project.getName();
        List<String> trustPatterns = VerifyTrustedArtifactsOffClasspath.trustPatterns(project.getProviders()
                .fileContents(project.getRootProject().getLayout().getProjectDirectory().file("gradle/verification-metadata.xml"))
                .getAsText().get());

        var verifyRuntimeClasspath = project.getTasks().register("verifyRuntimeClasspath", VerifyRuntimeClasspath.class, task -> {
            task.setGroup("verification");
            task.setDescription("Fails when a forbidden artifact is on the runtime classpath of the module.");
            task.getModuleName().set(projectName);
            task.getForbiddenGroups().addAll(VerifyRuntimeClasspath.FORBIDDEN_RUNTIME);
            if (VerifyRuntimeClasspath.EMBEDDED_DRIVER_MODULES.contains(projectName)) {
                task.getAllowedGroups().add(VerifyRuntimeClasspath.EMBEDDED_DRIVER_GROUP);
            }
            if (project.getPath().equals(VerifyRuntimeClasspath.TEST_PLATFORM)) {
                task.getAllowedGroups().add(VerifyRuntimeClasspath.TEST_PLATFORM_DRIVER_GROUP);
            }
            task.getRuntimeProjects().addAll(project.getConfigurations().getByName("runtimeClasspath").getIncoming()
                    .getResolutionResult().getRootComponent().map(JavaModulePlugin::projectPaths));
            task.getRuntimeArtifacts().addAll(externalArtifacts(project.getConfigurations().getByName("runtimeClasspath"))
                    .map(ids -> ids.stream().map(id -> id.getGroup() + ":" + id.getModule() + ":" + id.getVersion()).toList()));
        });
        // The notices cover what a release ships; the test platform is test code that no release artifact holds, so it has no such check.
        if (!project.getPath().equals(VerifyRuntimeClasspath.TEST_PLATFORM)) {
            var checkThirdPartyNotices = project.getTasks().register("checkThirdPartyNotices", VerifyThirdPartyNotices.class, task -> {
                task.setGroup("verification");
                task.setDescription("Verifies that THIRD_PARTY_NOTICES.md covers every external runtime dependency group of the module.");
                task.getNoticesFile().set(project.getRootProject().getLayout().getProjectDirectory().file("THIRD_PARTY_NOTICES.md"));
                task.getRuntimeGroups().addAll(externalArtifacts(project.getConfigurations().getByName("runtimeClasspath"))
                        .map(ids -> ids.stream().map(ModuleComponentIdentifier::getGroup).toList()));
            });
            project.getTasks().named("check", check -> check.dependsOn(checkThirdPartyNotices));
        }
        // Every resolvable configuration of the module: the compile, runtime, test and annotation processor classpaths and the
        // configurations the build adds (postgresDriverJar, pitest). Their set is read when the task is configured, after the plugins of
        // the module have added theirs.
        var verifyTrustedArtifacts = project.getTasks().register("verifyTrustedArtifactsOffClasspath",
                VerifyTrustedArtifactsOffClasspath.class, task -> {
                    task.setGroup("verification");
                    task.setDescription("Fails when an artifact that a trust rule of gradle/verification-metadata.xml matches is resolved "
                            + "on a configuration of the module.");
                    task.getCheckedScope().set(projectName);
                    task.getTrustedFilePatterns().set(trustPatterns);
                    project.getConfigurations().stream().filter(Configuration::isCanBeResolved).forEach(configuration ->
                            task.getResolvedFiles().addAll(VerifyTrustedArtifactsOffClasspath.resolvedFileNames(configuration)));
                });
        project.getTasks().named("check", check -> check.dependsOn(verifyRuntimeClasspath, verifyTrustedArtifacts));
    }

    /** The paths of the projects of the build in a resolved dependency graph. */
    private static List<String> projectPaths(ResolvedComponentResult root) {
        java.util.Set<String> paths = new java.util.TreeSet<>();
        java.util.Deque<ResolvedComponentResult> pending = new java.util.ArrayDeque<>(List.of(root));
        java.util.Set<ResolvedComponentResult> seen = new java.util.HashSet<>();
        while (!pending.isEmpty()) {
            ResolvedComponentResult component = pending.pop();
            if (!seen.add(component)) {
                continue;
            }
            if (component != root && component.getId() instanceof ProjectComponentIdentifier projectId) {
                paths.add(projectId.getProjectPath());
            }
            for (var dependency : component.getDependencies()) {
                if (dependency instanceof ResolvedDependencyResult resolved) {
                    pending.push(resolved.getSelected());
                }
            }
        }
        return List.copyOf(paths);
    }

    private static Provider<List<ModuleComponentIdentifier>> externalArtifacts(Configuration configuration) {
        return configuration.getIncoming()
                .artifactView(view -> view.componentFilter(id -> id instanceof ModuleComponentIdentifier))
                .getArtifacts().getResolvedArtifacts()
                .map(artifacts -> artifacts.stream()
                        .map(artifact -> (ModuleComponentIdentifier) artifact.getId().getComponentIdentifier()).toList());
    }

    static MinimalExternalModuleDependency library(VersionCatalog libs, String alias) {
        return libs.findLibrary(alias).orElseThrow(() -> new IllegalStateException("libs.versions.toml has no library " + alias)).get();
    }

    static String version(VersionCatalog libs, String alias) {
        return libs.findVersion(alias).orElseThrow(() -> new IllegalStateException("libs.versions.toml has no version " + alias))
                .getRequiredVersion();
    }

    /** group:name:version of a library of the catalog, as the notation of a constraint. */
    static String coordinates(VersionCatalog libs, String alias) {
        MinimalExternalModuleDependency dependency = library(libs, alias);
        return dependency.getModule().getGroup() + ":" + dependency.getModule().getName() + ":"
                + dependency.getVersionConstraint().getRequiredVersion();
    }
}
