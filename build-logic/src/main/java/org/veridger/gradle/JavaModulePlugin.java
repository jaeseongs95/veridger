// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import groovy.lang.GroovyObject;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.artifacts.result.ResolvedDependencyResult;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskCollection;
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
 * plugin ({@code id("veridger.java-module")}); nothing is pushed into a module from the root script, and the module configures nothing
 * but itself: what another project reads of it is in the configurations {@value #TEST_RESULTS} and {@value #TEST_LISTS}. The version is
 * the one of gradle.properties, which Gradle sets on every project.
 */
public class JavaModulePlugin implements Plugin<Project> {

    static final String AGGREGATED_JACOCO_XML = "build/reports/jacoco/jacocoAggregateReport/jacocoAggregateReport.xml";

    /** What the test tasks leave: the folder of the coverage data and the folder of the files for the ledger. */
    static final String TEST_RESULTS = "testResults";
    /** The lists of the tests that the discovery of each test task writes. */
    static final String TEST_LISTS = "testLists";

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("java-library");
        project.getPluginManager().apply("jacoco");

        Path root = project.getRootDir().toPath();
        project.setGroup("org.veridger");

        project.getTasks().withType(JacocoReport.class).configureEach(report -> {
            report.mustRunAfter(project.getTasks().withType(Test.class));
            report.getExecutionData().from(project.getLayout().getBuildDirectory().getAsFileTree().matching(p -> p.include("jacoco/*.exec")));
            report.getReports().getXml().getRequired().set(true);
            report.getReports().getHtml().getRequired().set(false);
        });

        if (project.file("src/main/java").isDirectory()) {
            String aggregatedXml = project.getRootDir().toPath().resolve(AGGREGATED_JACOCO_XML).toString();
            SonarExtension sonar = project.getExtensions().findByType(SonarExtension.class);
            if (sonar != null) {
                sonar.properties(properties -> properties.property("sonar.coverage.jacoco.xmlReportPaths", aggregatedXml));
                if (project.getPath().equals(VerifyRuntimeClasspath.TEST_PLATFORM)) {
                    // test code: analyzed as tests, not counted as product code that the tests must cover
                    sonar.properties(properties -> {
                        properties.property("sonar.sources", "");
                        properties.property("sonar.tests", project.getLayout().getProjectDirectory().dir("src").getAsFile()
                                .getAbsolutePath());
                    });
                }
            }
        }

        // The analysis plugin of the root project gives every module this task.
        project.getTasks().named(name -> Objects.equals(name, "sonarResolver")).configureEach(task ->
                task.notCompatibleWithConfigurationCache(
                        "the classpath resolver of SonarQube must not be serialized into the configuration cache"));

        project.getExtensions().configure(JavaPluginExtension.class,
                java -> java.getToolchain().getLanguageVersion().set(JavaLanguageVersion.of(25)));

        project.getConfigurations().configureEach(PatchedVersions::use);

        // JSONAssert brings android-json, a copy of org.json that parses without a limit of depth and gets no fixed release; the
        // tests compare JSON with JsonPath instead, so no configuration resolves it.
        project.getConfigurations().configureEach(
                configuration -> configuration.exclude(Map.of("group", "org.skyscreamer", "module", "jsonassert")));

        DependencyHandler dependencies = project.getDependencies();
        List<String> patched = List.of(Catalog.TOMCAT_EMBED_CORE, Catalog.TOMCAT_EMBED_EL, Catalog.TOMCAT_EMBED_WEBSOCKET,
                Catalog.LOGBACK_CLASSIC, Catalog.LOGBACK_CORE, Catalog.OBJENESIS);
        // Every source set gets the same versions, not only the main one: a source set of its own (the database feature of the
        // test platform) does not inherit the dependencies of main and would otherwise compile against the Boot baseline.
        project.getExtensions().getByType(SourceSetContainer.class).configureEach(sourceSet -> {
            String implementation = sourceSet.getImplementationConfigurationName();
            // The Boot BOM pins every managed version; the Spring AI BOM is declared for the MCP modules.
            dependencies.add(implementation, dependencies.platform(Catalog.SPRING_BOOT_BOM));
            dependencies.add(implementation, dependencies.platform(Catalog.SPRING_AI_BOM));
            // The Jackson 3 BOM of libs.versions.toml, above the Boot BOM baseline.
            dependencies.add(implementation, dependencies.platform(Catalog.JACKSON_BOM));
            patched.forEach(coordinates -> dependencies.getConstraints().add(implementation, coordinates));
        });
        dependencies.getConstraints().add("testImplementation", Catalog.POSTGRESQL);
        dependencies.add("testImplementation", "org.junit.jupiter:junit-jupiter");
        dependencies.add("testImplementation", "org.assertj:assertj-core");
        dependencies.add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher");
        project.getPluginManager().withPlugin("java-test-fixtures",
                _ -> dependencies.getConstraints().add("testFixturesImplementation", Catalog.POSTGRESQL));
        // JSpecify (Apache-2.0, version from the Boot BOM) writes the nullness of the code down: @NullMarked on a package and
        // @Nullable where null is a value. The compiler and the IDE read the annotations; no jar of the product ships them.
        project.getExtensions().getByType(SourceSetContainer.class).configureEach(sourceSet -> {
            String compileOnly = sourceSet.getCompileOnlyConfigurationName();
            dependencies.add(compileOnly, dependencies.platform(Catalog.SPRING_BOOT_BOM));
            dependencies.add(compileOnly, "org.jspecify:jspecify");
            // Lombok writes constructors, accessors and loggers while javac runs. Like JSpecify it stays out of every runtime
            // classpath (VerifyRuntimeClasspath); its settings are in lombok.config of the root directory.
            dependencies.add(compileOnly, Catalog.LOMBOK);
            dependencies.add(sourceSet.getAnnotationProcessorConfigurationName(), Catalog.LOMBOK);
        });

        project.getTasks().withType(JavaCompile.class).configureEach(compile -> {
            compile.getOptions().getRelease().set(25);
            compile.getOptions().setEncoding("UTF-8");
            // Without "processing": with a processor on the path javac also reports each annotation that no processor claims, and
            // those of JSpecify, Spring and JUnit are meant for other readers.
            compile.getOptions().getCompilerArgs().addAll(List.of("-Werror", "-Xlint:all,-processing", "-parameters"));
            // Lombok reads this file by itself, so Gradle has to be told that the classes depend on it.
            compile.getInputs().file(root.resolve("lombok.config")).withPropertyName("lombokConfig")
                    .withPathSensitivity(PathSensitivity.NONE);
        });

        project.getTasks().withType(Test.class).configureEach(test -> configureTest(project, test));

        registerSuites(project);
        registerChecks(project);
        applyTestAdapter(project, root.resolve("adapters/gradle/veridger-tests.gradle"));
        shareTestFiles(project);
    }

    /**
     * The test adapter of the product on the tests of the product, applied as a user applies it: every test task of the module leaves
     * the list of its tests and the result of each test case in build/veridger. The script is what the product ships, so it stays a
     * script; its extension has a class of the script, which only its properties reach from here.
     */
    private static void applyTestAdapter(Project project, Path script) {
        Configuration adapter = project.getConfigurations().create("veridgerAdapter", configuration -> {
            configuration.setCanBeConsumed(false);
            configuration.setTransitive(false);
        });
        adapter.getDependencies().addLater(project.provider(
                () -> project.getDependencies().project(Map.of("path", ":ledger-test-adapter"))));
        project.apply(Map.of("from", script));
        GroovyObject settings = (GroovyObject) project.getExtensions().getByName("veridgerTests");
        settings.setProperty("adapterFiles", adapter);
        settings.setProperty("suite", "java");
    }

    /** Hands the files of the tests to the root project, which joins those of all modules, without a look into the tasks of the module. */
    private static void shareTestFiles(Project project) {
        DirectoryProperty build = project.getLayout().getBuildDirectory();
        project.getConfigurations().register(TEST_RESULTS, configuration -> {
            configuration.setCanBeResolved(false);
            configuration.getOutgoing().artifact(build.dir("jacoco"),
                    coverage -> coverage.builtBy(project.getTasks().withType(Test.class)));
            configuration.getOutgoing().artifact(build.dir("veridger"),
                    results -> results.builtBy(project.getTasks().named(name -> name.startsWith("veridgerJoin"))));
        });
        var numbered = project.getTasks().register("verifyTestCases", VerifyTestCases.class, task -> {
            task.setGroup("verification");
            task.setDescription("Fails when a test that ran names no test case of the ledger.");
            task.getManifests().from(build.dir("veridger").map(files -> files.getAsFileTree()
                    .matching(names -> names.include("manifest.ndjson", "*-manifest.ndjson"))));
            task.getManifests().builtBy(project.getTasks().named(name -> name.startsWith("veridgerJoin")));
            // the files are joined after the tests, also when some failed
            task.dependsOn(project.getTasks().withType(Test.class));
        });
        project.getTasks().named("check", check -> check.dependsOn(numbered));
        TaskCollection<Task> discovery = project.getTasks()
                .named(name -> name.startsWith("veridgerDiscover") && name.endsWith("Cases"));
        project.getConfigurations().register(TEST_LISTS, configuration -> {
            configuration.setCanBeResolved(false);
            configuration.getOutgoing().artifacts(
                    project.provider(() -> discovery.stream().flatMap(task -> task.getOutputs().getFiles().getFiles().stream()).toList()),
                    list -> list.builtBy(discovery));
        });
    }

    /**
     * The test suites by size, next to the built-in test suite (small tests). Each is a source set of its own (src/&lt;suite&gt;/java) that
     * sees the main classes and the dependencies of the main code (the BOMs and patched versions with them). It adds the test libraries
     * of the built-in suite, with a test task of its own wired to check. Plain source sets, not JVM Test Suites: a JVM Test Suite adds
     * Gradle's own default JUnit Jupiter, whose metadata the dependency verification does not hold, next to the version of the Boot BOM.
     * The suites hold no test until a module's tests are moved into them; an empty suite costs nothing (NO-SOURCE).
     */
    private static void registerSuites(Project project) {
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
            dependencies.getConstraints().add(suite.getImplementationConfigurationName(), Catalog.POSTGRESQL);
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

    /**
     * The test tasks with a thread for each processor that run at the same time. One uses the whole machine. With more of them the
     * processes of low priority get no processor: the ones of closed browser pages do not end then, and their memory adds up.
     */
    static final int PROCESSOR_TASKS = 1;

    private static void configureTest(Project project, Test test) {
        // a test of Spring gets its beans through its constructor; without this, the constructor would need an annotation
        test.systemProperty("spring.test.constructor.autowire.mode", "all");
        test.useJUnitPlatform();
        // All time is UTC: the JVM default zone is pinned for the tests as well.
        test.jvmArgs("-Duser.timezone=UTC", "-Dfile.encoding=UTF-8");
        // A test JVM ends before the second compiler pays for itself: it, and a collector with a thread per processor, cost more processor
        // time than the tests of a Spring suite do. With the first compiler and the serial collector more test JVMs fit on the machine.
        test.jvmArgs("-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC");
        // A JVM starts with a heap of 1/64 of the memory of the machine and fills a part of it before it collects at all. The heap of a test
        // JVM starts small on every machine and grows as the tests need it; its largest size is not set here.
        test.setMinHeapSize("64m");
        // Optional limits of the test JVMs for machines with few resources. Without a property nothing is limited (Gradle defaults).
        // Pass them on the command line, e.g.
        // -Pledger.test.forks=1 -Pledger.test.dbParallel=1 -Pledger.test.maxHeapSize=1g -Pledger.test.activeProcessorCount=1
        // The process tests spend their time waiting for child processes (Windows PowerShell, cmd, sh, child JVMs), each in a sandbox of
        // its own test directory, so their classes run in two test JVMs at the same time; -Pledger.test.forks, read just below, sets
        // another number. They run beside the other test tasks; a module whose process tests hold a real time limit of the product
        // runs them alone ({@link TimedProcessTestsPlugin}).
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
        boolean readsTheSources = Objects.equals(test.getName(), TestSuites.REPOSITORY_SCAN) || Objects.equals(test.getName(), "test")
                && !project.file("src/" + TestSuites.REPOSITORY_SCAN + "/java").isDirectory();
        // The small tests and the tests that read the repository compute and share nothing, so their classes run at the same time. One
        // such task has a thread for each processor already: more of them at the same time take the memory of a JVM each and end no sooner.
        if (Objects.equals(test.getName(), "test") || Objects.equals(test.getName(), TestSuites.REPOSITORY_SCAN)) {
            ConcurrentClasses.perProcessor(test);
            test.usesService(project.getGradle().getSharedServices().registerIfAbsent("ledgerTestProcessors",
                    TestProcessorsService.class, spec -> spec.getMaxParallelUsages().set(PROCESSOR_TASKS)));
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
                .fileContents(project.getLayout().file(project.provider(() -> project.file(project.getRootDir()
                        .toPath().resolve("gradle/verification-metadata.xml")))))
                .getAsText().get());

        var verifyRuntimeClasspath = project.getTasks().register("verifyRuntimeClasspath", VerifyRuntimeClasspath.class, task -> {
            task.setGroup("verification");
            task.setDescription("Fails when a forbidden artifact is on the runtime classpath of the module.");
            task.getModuleName().set(projectName);
            task.getForbiddenGroups().addAll(VerifyRuntimeClasspath.FORBIDDEN_RUNTIME);
            if (project.getPath().equals(VerifyRuntimeClasspath.TEST_PLATFORM)) {
                task.getAllowedGroups().add(VerifyRuntimeClasspath.TEST_PLATFORM_DRIVER_GROUP);
            }
            task.getRuntimeProjects().addAll(project.getConfigurations().getByName("runtimeClasspath").getIncoming()
                    .getResolutionResult().getRootComponent().map(JavaModulePlugin::projectPaths));
            task.getRuntimeArtifacts().addAll(externalArtifacts(project.getConfigurations().getByName("runtimeClasspath"))
                    .map(ids -> ids.stream().map(id -> id.getGroup() + ":" + id.getModule() + ":" + id.getVersion()).toList()));
        });
        // The notices cover what a release ships; the test platform holds code used only for tests, which no release artifact holds, so it has no such check.
        if (!project.getPath().equals(VerifyRuntimeClasspath.TEST_PLATFORM)) {
            var checkThirdPartyNotices = project.getTasks().register("checkThirdPartyNotices", VerifyThirdPartyNotices.class, task -> {
                task.setGroup("verification");
                task.setDescription("Verifies that THIRD_PARTY_NOTICES.md covers every external runtime dependency group of the module.");
                task.getNoticesFile().fileValue(project.getRootDir().toPath().resolve("THIRD_PARTY_NOTICES.md").toFile());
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
}
