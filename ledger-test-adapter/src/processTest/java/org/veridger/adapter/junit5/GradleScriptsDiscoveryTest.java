// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.testing.Waits;

/**
 * The Gradle scripts of the adapter (adapters/gradle) run by a real Gradle build on a project with two test tasks: {@code test}
 * (src/test, tag {@code slow} excluded) and {@code integrationTest} (src/integrationTest, its own classes and class path, tag
 * {@code fixture} excluded), whose runtime does not inherit {@code testRuntimeOnly}. Each task is discovered with its own classes,
 * class path and tags, and each task that runs writes its own manifest and results with the adapter on its class path.
 *
 * <p>The build is a child process of the Gradle installation of this build, offline, and it runs in a daemon as the builds of a
 * user do: the launcher finds an idle daemon of the Gradle user home below or starts one, so there are as many daemons as builds
 * at the same time and not one for each build. A daemon goes back to its own folder after a build, so it holds none of the
 * folders of a test. The daemons are stopped after the last test, which waits until each has ended; should the test JVM be ended
 * before that, an idle daemon ends by itself.
 *
 * <p>The builds share one Gradle user home in the build folder of the module, apart from the one of the user. It is not in the
 * temporary folder of a test: Gradle loads native libraries from it, and Windows can refuse to delete a library for a moment
 * after the process that loaded it has ended.
 *
 * <p>The tests share nothing else that changes, so they run at the same time; the build script of the module limits how many.
 */
@Execution(ExecutionMode.CONCURRENT)
@VeridgerKind("CLI")
class GradleScriptsDiscoveryTest {

    private static final Path REPOSITORY = Path.of(System.getProperty("veridger.repo.root"));
    private static final Pattern CASE_ID = Pattern.compile("SHOP-TC-[A-Z]+-[0-9]{4}");
    /** What the fixtures of several projects import. */
    private static final String IMPORTS = """
            import org.junit.jupiter.api.Test;
            import org.veridger.adapter.junit5.VeridgerCase;
            import org.veridger.adapter.junit5.VeridgerKind;
            """;
    private static final long BUILD_MINUTES = 5;
    /** How often the processes that the build started are read while it runs. */
    private static final long WATCH_MILLIS = 100;
    /** An idle daemon that nobody stopped ends after this time. */
    private static final long DAEMON_IDLE_MILLIS = TimeUnit.MINUTES.toMillis(2);
    /** The daemons that the launchers started. */
    private static final Set<ProcessHandle> DAEMONS = ConcurrentHashMap.newKeySet();
    /** The folder of the launchers and of their output: it outlives the daemons, as the folder of a test does not. */
    @TempDir
    private static Path launchers;

    /** How a script is applied, and where it writes for the task {@code test}, for another task and for the discovery. */
    @RequiredArgsConstructor
    enum Script {
        INIT("veridger-init.gradle") {
            @Override
            String buildScriptLine(Path script) {
                return "";
            }

            @Override
            List<String> arguments(Path script) {
                return List.of("--init-script", script.toString(),
                        "-Pveridger.manifest.out=build/veridger/manifest.ndjson",
                        "-Pveridger.results.out=build/veridger/results.ndjson");
            }

            @Override
            String output(String task, String file) {
                return "build/veridger/" + (task.equals("test") ? file : "root-" + task + "-" + file);
            }
        },
        APPLY_FROM("veridger-tests.gradle") {
            @Override
            String buildScriptLine(Path script) {
                return "apply from: '" + slashes(script) + "'\n";
            }

            @Override
            List<String> arguments(Path script) {
                return List.of();
            }

            @Override
            String output(String task, String file) {
                return "build/veridger/" + (task.equals("test") ? file : task + "-" + file);
            }
        };

        final String fileName;

        abstract String buildScriptLine(Path script);

        abstract List<String> arguments(Path script);

        /** The path, relative to the project, of the file named {@code file} that the task writes. */
        abstract String output(String task, String file);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1593")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("veridgerDiscoverTests discovers the cases of every test task with the classes, class path and tags of that task")
    void discoveryCoversEveryTestTask(Script script, @TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);

        run(project, script, scriptFile, "veridgerDiscoverTests");

        assertThat(caseIds(project.resolve(script.output("test", "manifest.ndjson"))))
                .containsExactlyInAnyOrder("SHOP-TC-UNIT-0001", "SHOP-TC-INT-0001");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1594")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("every test task that runs carries the adapter and writes its own manifest and results")
    void everyTestTaskWritesItsOwnFiles(Script script, @TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);

        run(project, script, scriptFile, "test", "integrationTest");

        for (String file : List.of("manifest.ndjson", "results.ndjson")) {
            assertThat(caseIds(project.resolve(script.output("test", file)))).as("test %s", file)
                    .containsExactly("SHOP-TC-UNIT-0001");
            assertThat(caseIds(project.resolve(script.output("integrationTest", file)))).as("integrationTest %s", file)
                    .containsExactly("SHOP-TC-INT-0001");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1623")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("a task whose classes each run in a JVM of their own writes the results of all of them into its files, also when a "
            + "test failed, and nothing of the run before stays")
    void everyTestJvmOfATaskIsInItsFiles(Script script, @TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);
        Files.writeString(project.resolve("build.gradle"), "test { maxParallelForks = 2; forkEvery = 1 }\n", StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);
        for (int number = 11; number <= 13; number++) {
            write(project.resolve("src/test/java/p/Part" + number + "Test.java"), "package p;\n" + IMPORTS
                    + "@VeridgerKind(\"UNIT\") class Part" + number + "Test { @Test @VeridgerCase(\"SHOP-TC-UNIT-00" + number
                    + "\") void part() { " + (number == 12 ? "throw new AssertionError(\"broken\");" : "") + " } }\n");
        }

        Result failing = build(project, script, scriptFile, adapterJar(), "test");

        assertThat(failing.exit()).as("exit of the fixture build:%n%s", failing.log()).isNotZero();
        for (String file : List.of("manifest.ndjson", "results.ndjson")) {
            assertThat(caseIds(project.resolve(script.output("test", file)))).as(file).containsExactlyInAnyOrder(
                    "SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0011", "SHOP-TC-UNIT-0012", "SHOP-TC-UNIT-0013");
        }
        assertThat(Files.readAllLines(project.resolve(script.output("test", "results.ndjson"))))
                .filteredOn(line -> line.contains("\"FAIL\"")).singleElement().asString().contains("SHOP-TC-UNIT-0012");

        Files.delete(project.resolve("src/test/java/p/Part12Test.java"));
        run(project, script, scriptFile, "test");
        assertThat(caseIds(project.resolve(script.output("test", "results.ndjson")))).containsExactlyInAnyOrder(
                "SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0011", "SHOP-TC-UNIT-0013");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1624")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("a build that runs the tests and veridgerDiscoverTests leaves the list of every test task, whichever is named first")
    void theListStaysCompleteWhenTheTestsRunToo(Script script, @TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);

        run(project, script, scriptFile, "veridgerDiscoverTests", "test");

        assertThat(caseIds(project.resolve(script.output("test", "manifest.ndjson")))).containsExactlyInAnyOrder(
                "SHOP-TC-UNIT-0001", "SHOP-TC-INT-0001");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1595")
    @Test
    @DisplayName("the init script also takes a project that a lazily configured task of another project makes Gradle evaluate")
    void initScriptTakesAProjectEvaluatedFromALazyAction(@TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = project.resolve("scripts").resolve(Script.INIT.fileName);
        Files.createDirectories(scriptFile.getParent());
        Files.copy(REPOSITORY.resolve("adapters/gradle").resolve(Script.INIT.fileName), scriptFile);
        write(project.resolve("settings.gradle"), "rootProject.name = 'fixture'\ninclude 'lib'\n");
        // The task of the root project is realized while the root is configured, and its configuration reads the files of a
        // configuration that depends on lib: Gradle evaluates lib inside that lazy action.
        write(project.resolve("build.gradle"), """
                configurations { libs }
                dependencies { libs project(path: ':lib') }
                def reading = tasks.register('reading') { inputs.files(configurations.libs.files) }
                reading.get()
                """);
        write(project.resolve("lib/build.gradle"), "plugins { id 'java' }\ndependencies { testImplementation files("
                + junitLibraries() + ") }\n");
        write(project.resolve("lib/src/test/java/p/LibTest.java"), "package p;\nclass LibTest { }\n");

        run(project, Script.INIT, scriptFile, ":lib:veridgerDiscoverTests");

        assertThat(project.resolve("build/veridger/_lib-manifest.ndjson")).isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1596")
    @Test
    @DisplayName("the init script gives every project and task a file of its own, also where their names differ only in a "
            + "character that a file name cannot hold or in a task named like the discovery")
    void initScriptNamesEveryFileApart(@TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = project.resolve("scripts").resolve(Script.INIT.fileName);
        Files.createDirectories(scriptFile.getParent());
        Files.copy(REPOSITORY.resolve("adapters/gradle").resolve(Script.INIT.fileName), scriptFile);
        String libraries = junitLibraries();
        write(project.resolve("settings.gradle"), "rootProject.name = 'fixture'\ninclude 'a:b', 'a_b'\n");
        write(project.resolve("build.gradle"), """
                subprojects { if (path != ':a') {
                    apply plugin: 'java'
                    dependencies {
                        testImplementation files(%s)
                        testCompileOnly files('%s')
                    }
                    test { useJUnitPlatform() }
                } }
                project(':a_b') {
                    tasks.register('discover', Test) {
                        testClassesDirs = sourceSets.test.output.classesDirs
                        classpath = sourceSets.test.runtimeClasspath
                        useJUnitPlatform()
                    }
                }
                """.formatted(libraries, adapterJar()));
        write(project.resolve("a/b/src/test/java/p/NestedTest.java"), "package p;\n" + IMPORTS
                + "@VeridgerKind(\"UNIT\") class NestedTest { @Test @VeridgerCase(\"SHOP-TC-UNIT-0011\") void nested() { } }\n");
        write(project.resolve("a_b/src/test/java/p/FlatTest.java"), "package p;\n" + IMPORTS
                + "@VeridgerKind(\"UNIT\") class FlatTest { @Test @VeridgerCase(\"SHOP-TC-UNIT-0012\") void flat() { } }\n");

        run(project, Script.INIT, scriptFile, "test", ":a_b:discover", "veridgerDiscoverTests");

        Path out = project.resolve("build/veridger");
        assertThat(caseIds(out.resolve("_a_b-test-results.ndjson"))).containsExactly("SHOP-TC-UNIT-0011");
        assertThat(caseIds(out.resolve("_a~005Fb-test-results.ndjson"))).containsExactly("SHOP-TC-UNIT-0012");
        assertThat(caseIds(out.resolve("_a~005Fb-discover-results.ndjson"))).containsExactly("SHOP-TC-UNIT-0012");
        assertThat(caseIds(out.resolve("_a_b-manifest.ndjson"))).containsExactly("SHOP-TC-UNIT-0011");
        assertThat(caseIds(out.resolve("_a~005Fb-manifest.ndjson"))).containsExactly("SHOP-TC-UNIT-0012");
        assertThat(caseIds(out.resolve("_a~005Fb-discover-manifest.ndjson"))).containsExactly("SHOP-TC-UNIT-0012");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1597")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("test tasks whose names differ only in the case of a letter, or hold a character that needs encoding, are "
            + "discovered each on its own and never share a file")
    void taskNamesThatDifferOnlyInCaseStayApart(Script script, @TempDir Path project)
            throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);
        Files.writeString(project.resolve("build.gradle"), """
                ['IntegrationTest', 'wide_test'].each { String name ->
                    tasks.register(name, Test) {
                        testClassesDirs = sourceSets.test.output.classesDirs
                        classpath = sourceSets.test.runtimeClasspath
                        useJUnitPlatform { includeTags 'slow' }
                        // Gradle itself mixes up its result folders on Linux when they differ only in the case of a letter
                        binaryResultsDirectory = layout.buildDirectory.dir("own/$name/binary")
                        reports.junitXml.outputLocation = layout.buildDirectory.dir("own/$name/xml")
                        reports.html.outputLocation = layout.buildDirectory.dir("own/$name/html")
                    }
                }
                """, StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        run(project, script, scriptFile, "veridgerDiscoverTests", "integrationTest", "IntegrationTest", "wide_test");

        assertThat(caseIds(project.resolve(script.output("test", "manifest.ndjson")))).as("discovered tests")
                .containsExactlyInAnyOrder("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002", "SHOP-TC-INT-0001");
        assertThat(caseIds(project.resolve(script.output("integrationTest", "results.ndjson"))))
                .containsExactly("SHOP-TC-INT-0001");
        assertThat(caseIds(project.resolve(script.output("IntegrationTest~2", "results.ndjson"))))
                .containsExactly("SHOP-TC-UNIT-0002");
        assertThat(caseIds(project.resolve(script.output("wide~005Ftest", "results.ndjson"))))
                .containsExactly("SHOP-TC-UNIT-0002");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1598")
    @Test
    @DisplayName("the init script gives projects whose paths differ only in the case of a letter a file each")
    void projectPathsThatDifferOnlyInCaseStayApart(@TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = project.resolve("scripts").resolve(Script.INIT.fileName);
        Files.createDirectories(scriptFile.getParent());
        Files.copy(REPOSITORY.resolve("adapters/gradle").resolve(Script.INIT.fileName), scriptFile);
        write(project.resolve("settings.gradle"), """
                rootProject.name = 'fixture'
                include 'lib', 'Lib'
                project(':Lib').projectDir = file('other')
                """);
        write(project.resolve("build.gradle"), """
                subprojects {
                    apply plugin: 'java'
                    dependencies {
                        testImplementation files(%s)
                        testCompileOnly files('%s')
                    }
                    test { useJUnitPlatform() }
                }
                """.formatted(junitLibraries(), adapterJar()));
        write(project.resolve("lib/src/test/java/p/LowerTest.java"), "package p;\n" + IMPORTS
                + "@VeridgerKind(\"UNIT\") class LowerTest { @Test @VeridgerCase(\"SHOP-TC-UNIT-0021\") void lower() { } }\n");
        write(project.resolve("other/src/test/java/p/UpperTest.java"), "package p;\n" + IMPORTS
                + "@VeridgerKind(\"UNIT\") class UpperTest { @Test @VeridgerCase(\"SHOP-TC-UNIT-0022\") void upper() { } }\n");

        run(project, Script.INIT, scriptFile, "veridgerDiscoverTests");

        Path out = project.resolve("build/veridger");
        assertThat(caseIds(out.resolve("_lib-manifest.ndjson"))).containsExactly("SHOP-TC-UNIT-0021");
        assertThat(caseIds(out.resolve("_Lib~2-manifest.ndjson"))).containsExactly("SHOP-TC-UNIT-0022");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1599")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("the suite and the variant stand in the files; with the configuration cache, a second build warns of files that the "
            + "adapter refused to write, and its discovery fails naming the class")
    void settingsAndRefusalsUnderTheConfigurationCache(Script script, @TempDir Path project)
            throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);
        Path manifest = project.resolve(script.output("test", "manifest.ndjson"));
        String[] arguments = { "--configuration-cache", "--continue", "test", "veridgerDiscoverTests",
                "-Pveridger.suite=backend", "-Pveridger.variant=ubuntu" };

        run(project, script, scriptFile, arguments);
        assertThat(Files.readString(manifest, StandardCharsets.UTF_8)).contains("\"suite\":\"backend\"");
        assertThat(Files.readString(project.resolve(script.output("test", "results.ndjson")), StandardCharsets.UTF_8))
                .contains("\"suite\":\"backend\",\"variant\":\"ubuntu\"");

        Path source = project.resolve("src/test/java/p/SmallTest.java");
        write(source, Files.readString(source, StandardCharsets.UTF_8).replace("@VeridgerKind(\"UNIT\")", ""));
        Result second = build(project, script, scriptFile, adapterJar(), arguments);

        assertThat(second.exit()).as("exit of the second build:%n%s", second.log()).isNotZero();
        assertThat(second.log()).as("the second build reuses the configuration").contains("Reusing configuration cache");
        assertThat(second.log()).contains("the adapter did not write")
                .contains("p.SmallTest: the kind of its tests is missing");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1600")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("a test task created after the projects are evaluated fails the build instead of running without the adapter")
    void aTestTaskCreatedLateFailsTheBuild(Script script, @TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);
        Files.writeString(project.resolve("build.gradle"), """
                gradle.projectsEvaluated {
                    tasks.register('lateTest', Test) {
                        testClassesDirs = sourceSets.test.output.classesDirs
                        classpath = sourceSets.test.runtimeClasspath
                        useJUnitPlatform()
                    }
                }
                """, StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        Result result = build(project, script, scriptFile, adapterJar(), "lateTest");

        assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isNotZero();
        assertThat(result.log()).contains("lateTest was created after the projects were evaluated");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1601")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("an adapter jar path that names no file fails the build instead of running the tests without the adapter")
    void aMissingAdapterJarFailsTheBuild(Script script, @TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);

        Result result = build(project, script, scriptFile, slashes(project.resolve("no-such-adapter.jar")), "test");

        assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isNotZero();
        assertThat(result.log()).contains("no-such-adapter.jar");
        assertThat(project.resolve(script.output("test", "results.ndjson"))).doesNotExist();
    }

    /** The exit value and the output of a fixture build. */
    private record Result(int exit, String log) {
    }

    @AfterAll
    static void stopTheDaemons() throws IOException, InterruptedException {
        Result stopped = launch(List.of("--stop"));
        List<ProcessHandle> left = new ArrayList<>();
        // Not by onExit(): it waits for the number of the process, which Windows may have given to another one by now.
        for (ProcessHandle daemon : DAEMONS) {
            if (!Waits.until(Duration.ofMinutes(1), () -> !daemon.isAlive())) {
                daemon.destroyForcibly();
                left.add(daemon);
            }
        }
        assertThat(stopped.exit()).as("exit of gradle --stop:%n%s", stopped.log()).isZero();
        assertThat(left).as("the daemons that did not end when they were stopped:%n%s", stopped.log()).isEmpty();
    }

    private static String adapterJar() {
        return slashes(Path.of(System.getProperty("veridger.adapter.jar")));
    }

    private static void run(Path project, Script script, Path scriptFile, String... tasks)
            throws IOException, InterruptedException {
        Result result = build(project, script, scriptFile, adapterJar(), tasks);
        assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isZero();
    }

    private static Result build(Path project, Script script, Path scriptFile, String adapterJar, String... tasks)
            throws IOException, InterruptedException {
        List<String> arguments = new ArrayList<>(List.of("--daemon", "-Dorg.gradle.daemon.idletimeout=" + DAEMON_IDLE_MILLIS,
                "--offline", "--no-watch-fs", "--stacktrace", "--project-dir", project.toString()));
        arguments.addAll(List.of(tasks));
        arguments.addAll(script.arguments(scriptFile));
        arguments.add("-Pveridger.adapter.jar=" + adapterJar);
        return launch(arguments);
    }

    /** Runs the launcher of Gradle on the Gradle user home of these tests. */
    private static Result launch(List<String> arguments) throws IOException, InterruptedException {
        Path launcher;
        try (Stream<Path> libraries = Files.list(Path.of(System.getProperty("veridger.gradle.home"), "lib"))) {
            launcher = libraries.filter(file -> file.getFileName().toString().matches("gradle-gradle-cli-main-.+\\.jar"))
                    .findFirst().orElseThrow();
        }
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", launcher.toString(), "--gradle-user-home", System.getProperty("veridger.gradle.user.home")));
        command.addAll(arguments);
        Path log = Files.createTempFile(launchers, "gradle", ".log");
        Process build = new ProcessBuilder(command).directory(launchers.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(BUILD_MINUTES);
        while (!build.waitFor(WATCH_MILLIS, TimeUnit.MILLISECONDS)) {
            // The one child that a launcher starts is a daemon; once the launcher has ended, the daemon is no longer its child.
            build.children().forEach(DAEMONS::add);
            if (System.nanoTime() - deadline > 0) {
                // A daemon ends the build whose launcher is gone; the daemons themselves are stopped after the last test.
                build.destroyForcibly().waitFor();
                throw new AssertionError("the fixture build did not end in " + BUILD_MINUTES + " minutes:\n"
                        + Files.readString(log, StandardCharsets.UTF_8));
            }
        }
        return new Result(build.exitValue(), Files.readString(log, StandardCharsets.UTF_8));
    }

    /** Writes the project and a copy of the script under test; returns the copy. */
    private static Path fixture(Path project, Script script) throws IOException {
        Path scriptFile = project.resolve("scripts").resolve(script.fileName);
        Files.createDirectories(scriptFile.getParent());
        Files.copy(REPOSITORY.resolve("adapters/gradle").resolve(script.fileName), scriptFile);
        String libraries = junitLibraries();
        write(project.resolve("settings.gradle"), "rootProject.name = 'fixture'\n");
        write(project.resolve("build.gradle"), """
                plugins { id 'java' }
                def junit = files(%s)
                // the annotations to compile with; at run time the adapter must come from the script under test
                def annotations = files('%s')
                dependencies {
                    testImplementation junit
                    testCompileOnly annotations
                }
                sourceSets {
                    integrationTest {
                        compileClasspath += sourceSets.main.output + junit + annotations
                        runtimeClasspath += sourceSets.main.output + junit
                    }
                }
                tasks.register('integrationTest', Test) {
                    testClassesDirs = sourceSets.integrationTest.output.classesDirs
                    classpath = sourceSets.integrationTest.runtimeClasspath
                    useJUnitPlatform { excludeTags 'fixture' }
                }
                test { useJUnitPlatform { excludeTags 'slow' } }
                """.formatted(libraries, adapterJar()) + script.buildScriptLine(scriptFile));
        write(project.resolve("src/test/java/p/SmallTest.java"), """
                package p;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;
                @VeridgerKind("UNIT")
                class SmallTest {
                    @Test @VeridgerCase("SHOP-TC-UNIT-0001") void small() { }
                    @Tag("slow") @Test @VeridgerCase("SHOP-TC-UNIT-0002") void slow() { }
                }
                """);
        write(project.resolve("src/integrationTest/java/p/WideTest.java"), """
                package p;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;
                @VeridgerKind("INT")
                class WideTest {
                    @Test @VeridgerCase("SHOP-TC-INT-0001") void wide() { }
                    @Tag("fixture") @Test @VeridgerCase("SHOP-TC-INT-0002") void excluded() { }
                }
                """);
        return scriptFile;
    }

    /** The JUnit jars of the test JVM, as the arguments of a Groovy files(...) call. */
    private static String junitLibraries() {
        return Arrays.stream(System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator)))
                .filter(entry -> {
                    String name = Path.of(entry).getFileName().toString();
                    return name.endsWith(".jar") && (name.startsWith("junit-") || name.startsWith("opentest4j-")
                            || name.startsWith("apiguardian-"));
                })
                .map(entry -> "'" + slashes(Path.of(entry)) + "'")
                .collect(Collectors.joining(", "));
    }

    /** The numbers in an NDJSON file, which must exist. */
    private static List<String> caseIds(Path file) throws IOException {
        assertThat(file).as("written file").isRegularFile();
        return CASE_ID.matcher(Files.readString(file, StandardCharsets.UTF_8)).results().map(MatchResult::group).toList();
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static String slashes(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }
}
