// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.BeforeParameterizedClassInvocation;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.attestation.Sha256Hex;
import org.veridger.testing.Waits;

/**
 * The Gradle scripts of the adapter (adapters/gradle) run by a real Gradle build on a project with two test tasks: {@code test}
 * (src/test, tag {@code slow} excluded) and {@code integrationTest} (src/integrationTest, its own classes and class path, tag
 * {@code fixture} excluded), whose runtime does not inherit {@code testRuntimeOnly}. Each task is discovered with its own classes,
 * class path and tags, and each task that runs writes its own manifest and results with the adapter on its class path.
 *
 * <p>Each start of Gradle takes seconds, so the tests of what a build writes share the builds of one project; a build that Gradle
 * refuses to start has a test of its own.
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
 * <p>The projects share nothing else that changes, so their builds run at the same time; the build script of the module limits how
 * many.
 */
@Execution(ExecutionMode.CONCURRENT)
@VeridgerKind("CLI")
class GradleScriptsDiscoveryTest {

    private static final Path REPOSITORY = Path.of(System.getProperty("veridger.repo.root"));
    private static final Pattern CASE_ID = Pattern.compile("SHOP-TC-[A-Z]+-[0-9]{4}");
    private static final long BUILD_MINUTES = 5;
    /** How often the processes that the build started are read while it runs. */
    private static final long WATCH_MILLIS = 100;
    /** An idle daemon that nobody stopped ends after this time. */
    private static final long DAEMON_IDLE_MILLIS = TimeUnit.MINUTES.toMillis(2);
    /** The daemons that the launchers started. */
    private static final Set<ProcessHandle> DAEMONS = ConcurrentHashMap.newKeySet();
    /**
     * The folder of the launchers and of their output, and of the projects whose builds several tests look at: it outlives the
     * daemons, as the folder of a test does not.
     */
    @TempDir
    private static Path shared;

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
                return "build/veridger/" + ("test".equals(task) ? file : "root-" + task + "-" + file);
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
                return "build/veridger/" + ("test".equals(task) ? file : task + "-" + file);
            }
        };

        final String fileName;

        abstract String buildScriptLine(Path script);

        abstract List<String> arguments(Path script);

        /** The path, relative to the project, of the file named {@code file} that the task writes. */
        abstract String output(String task, String file);
    }

    /**
     * What two builds of one project leave behind, for each script. The first build runs the discovery and the test tasks, one of
     * them with a JVM for each class and with a test that fails. Before the second one that test is gone, and a class of
     * {@code integrationTest} no longer states its kind. The scripts share no code, so each of them is run.
     */
    @Nested
    @ParameterizedClass
    @EnumSource(Script.class)
    @RequiredArgsConstructor
    class OneProjectBuiltTwice {

        private static final String[] BUILD = { "--configuration-cache", "--continue", "veridgerDiscoverTests", "test",
                "integrationTest", "IntegrationTest", "wide_test", "-Pveridger.suite=backend", "-Pveridger.variant=ubuntu" };

        /**
         * What the builds of a project left behind.
         *
         * @param first     the text of each file that the first build wrote, by its path in the project
         * @param second    the same after the second build
         * @param secondLog the output of the second build
         */
        private record Builds(Map<String, String> first, Map<String, String> second, String secondLog) {
        }

        private static final Map<Script, Builds> BUILDS = new ConcurrentHashMap<>();

        private final Script script;

        @BeforeParameterizedClassInvocation
        static void buildTwice(Script script) throws IOException, InterruptedException {
            Path project = Files.createDirectory(shared.resolve(script.name()));
            Path scriptFile = fixture(project, script);
            Files.writeString(project.resolve("build.gradle"), """
                    test { maxParallelForks = 2; forkEvery = 1 }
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
            writeTestClass(project, "Passing", "SHOP-TC-UNIT-0011", "");
            writeTestClass(project, "Failing", "SHOP-TC-UNIT-0012", "throw new AssertionError(\"broken\");");

            Result failing = build(project, script, scriptFile, adapterJar(), BUILD);
            assertThat(failing.exit()).as("exit of the first build:%n%s", failing.log()).isNotZero();
            Map<String, String> first = written(project, script);

            Files.delete(project.resolve("src/test/java/p/FailingTest.java"));
            Path wide = project.resolve("src/integrationTest/java/p/WideTest.java");
            write(wide, Files.readString(wide, StandardCharsets.UTF_8).replace("@VeridgerKind(\"INT\")", ""));
            Result refused = build(project, script, scriptFile, adapterJar(), BUILD);
            assertThat(refused.exit()).as("exit of the second build:%n%s", refused.log()).isNotZero();
            BUILDS.put(script, new Builds(first, written(project, script), refused.log()));
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1593")
        @Test
        @DisplayName("veridgerDiscoverTests discovers the cases of every test task with the classes, class path and tags of that task")
        void discoveryCoversEveryTestTask() {
            assertThat(caseIds(builds().first(), "test", "manifest.ndjson")).containsExactlyInAnyOrder("SHOP-TC-UNIT-0001",
                    "SHOP-TC-UNIT-0002", "SHOP-TC-UNIT-0011", "SHOP-TC-UNIT-0012", "SHOP-TC-INT-0001");
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1624")
        @Test
        @DisplayName("a build that runs the tests and veridgerDiscoverTests leaves the list of every test task, whichever is named first")
        void theDiscoveryIsTheLastToWriteTheNamedManifest() {
            assertThat(text(builds().first(), "test", "manifest.ndjson").lines()).first().asString()
                    .contains("\"tool\":\"veridger-gradle-discovery\"");
            assertThat(text(builds().second(), "test", "manifest.ndjson").lines()).first().asString()
                    .as("the discovery of the second build was refused").contains("\"tool\":\"veridger-gradle-adapter\"");
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1594")
        @Test
        @DisplayName("every test task that runs carries the adapter and writes its own manifest and results")
        void everyTestTaskWritesItsOwnFiles() {
            assertThat(caseIds(builds().first(), "integrationTest", "manifest.ndjson")).containsExactly("SHOP-TC-INT-0001");
            assertThat(caseIds(builds().first(), "integrationTest", "results.ndjson")).containsExactly("SHOP-TC-INT-0001");
            // the discovery of the first build replaced the manifest of the task test; that of the second build was refused
            assertThat(caseIds(builds().second(), "test", "manifest.ndjson")).containsExactlyInAnyOrder(
                    "SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0011");
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1623")
        @Test
        @DisplayName("a task whose classes each run in a JVM of their own writes the results of all of them into its files, also when a "
                + "test failed, and nothing of the run before stays")
        void everyTestJvmOfATaskIsInItsFiles() {
            assertThat(caseIds(builds().first(), "test", "results.ndjson")).containsExactlyInAnyOrder(
                    "SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0011", "SHOP-TC-UNIT-0012");
            assertThat(text(builds().first(), "test", "results.ndjson").lines()).filteredOn(line -> line.contains("\"FAIL\""))
                    .singleElement().asString().contains("SHOP-TC-UNIT-0012");

            assertThat(caseIds(builds().second(), "test", "results.ndjson")).containsExactlyInAnyOrder(
                    "SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0011");
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1597")
        @Test
        @DisplayName("test tasks whose names differ only in the case of a letter, or hold a character that needs encoding, are "
                + "discovered each on its own and never share a file")
        void taskNamesThatDifferOnlyInCaseStayApart() {
            assertThat(caseIds(builds().first(), "integrationTest", "results.ndjson")).containsExactly("SHOP-TC-INT-0001");
            assertThat(caseIds(builds().first(), "IntegrationTest~2", "results.ndjson")).containsExactly("SHOP-TC-UNIT-0002");
            assertThat(caseIds(builds().first(), "wide~005Ftest", "results.ndjson")).containsExactly("SHOP-TC-UNIT-0002");
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1599")
        @Test
        @DisplayName("the suite and the variant stand in the files; with the configuration cache, a second build warns of files that the "
                + "adapter refused to write, and its discovery fails naming the class")
        void settingsAndRefusalsUnderTheConfigurationCache() {
            assertThat(text(builds().first(), "test", "manifest.ndjson")).contains("\"suite\":\"backend\"");
            assertThat(text(builds().first(), "test", "results.ndjson")).contains("\"suite\":\"backend\",\"variant\":\"ubuntu\"");

            assertThat(builds().secondLog()).as("the second build reuses the configuration").contains("Reusing configuration cache");
            assertThat(builds().secondLog()).contains("the adapter did not write").contains("p.WideTest: the kind of its tests is missing");
            assertThat(builds().second()).doesNotContainKey(script.output("integrationTest", "results.ndjson"));
        }

        private Builds builds() {
            return Objects.requireNonNull(BUILDS.get(script));
        }

        /** The files for the ledger that stand in the project now. */
        private static Map<String, String> written(Path project, Script script) throws IOException {
            Map<String, String> files = new HashMap<>();
            for (String task : List.of("test", "integrationTest", "IntegrationTest~2", "wide~005Ftest")) {
                for (String name : List.of("manifest.ndjson", "results.ndjson")) {
                    Path file = project.resolve(script.output(task, name));
                    if (Files.isRegularFile(file)) {
                        files.put(script.output(task, name), Files.readString(file, StandardCharsets.UTF_8));
                    }
                }
            }
            return files;
        }

        private String text(Map<String, String> files, String task, String name) {
            assertThat(files).as("written files").containsKey(script.output(task, name));
            return files.getOrDefault(script.output(task, name), "");
        }

        private List<String> caseIds(Map<String, String> files, String task, String name) {
            return GradleScriptsDiscoveryTest.caseIds(text(files, task, name));
        }
    }

    /** What one build with the init script leaves behind for a build of several projects. */
    @Nested
    class SeveralProjects {

        private static final String OUT = "build/veridger/";
        private static Path project = Path.of("");

        @BeforeAll
        static void build() throws IOException, InterruptedException {
            project = Files.createDirectory(shared.resolve("several"));
            Path scriptFile = copyOf(Script.INIT, project);
            write(project.resolve("settings.gradle"), """
                    rootProject.name = 'fixture'
                    include 'a:b', 'a_b', 'lib', 'Lib', 'lazy'
                    project(':Lib').projectDir = file('other')
                    """);
            // The task "reading" of the root project is realized while the root is configured, and its configuration reads the files
            // of a configuration that depends on lazy: Gradle evaluates lazy inside that action.
            write(project.resolve("build.gradle"), """
                    subprojects { if (path != ':a' && path != ':lazy') {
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
                    configurations { libs }
                    dependencies { libs project(path: ':lazy') }
                    def reading = tasks.register('reading') { inputs.files(configurations.libs.files) }
                    reading.get()
                    """.formatted(junitLibraries(), adapterJar()));
            write(project.resolve("lazy/build.gradle"), "plugins { id 'java' }\ndependencies { testImplementation files("
                    + junitLibraries() + ") }\n");
            write(project.resolve("lazy/src/test/java/p/LazyTest.java"), "package p;\nclass LazyTest { }\n");
            writeTestClass(project.resolve("a/b"), "Nested", "SHOP-TC-UNIT-0011", "");
            writeTestClass(project.resolve("a_b"), "Flat", "SHOP-TC-UNIT-0012", "");
            writeTestClass(project.resolve("lib"), "Lower", "SHOP-TC-UNIT-0021", "");
            writeTestClass(project.resolve("other"), "Upper", "SHOP-TC-UNIT-0022", "");

            Result result = GradleScriptsDiscoveryTest.build(project, Script.INIT, scriptFile, adapterJar(), ":a:b:test", ":a_b:test",
                    ":a_b:discover", "veridgerDiscoverTests");
            assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isZero();
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1595")
        @Test
        @DisplayName("the init script also takes a project that a lazily configured task of another project makes Gradle evaluate")
        void aProjectEvaluatedFromALazyAction() {
            assertThat(project.resolve(OUT + "_lazy-manifest.ndjson")).isRegularFile();
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1596")
        @Test
        @DisplayName("the init script gives every project and task a file of its own, also where their names differ only in a "
                + "character that a file name cannot hold or in a task named like the discovery")
        void everyFileHasANameOfItsOwn() throws IOException {
            assertThat(caseIds("_a_b-test-results.ndjson")).containsExactly("SHOP-TC-UNIT-0011");
            assertThat(caseIds("_a~005Fb-test-results.ndjson")).containsExactly("SHOP-TC-UNIT-0012");
            assertThat(caseIds("_a~005Fb-discover-results.ndjson")).containsExactly("SHOP-TC-UNIT-0012");
            assertThat(caseIds("_a_b-manifest.ndjson")).containsExactly("SHOP-TC-UNIT-0011");
            assertThat(caseIds("_a~005Fb-manifest.ndjson")).containsExactly("SHOP-TC-UNIT-0012");
            assertThat(caseIds("_a~005Fb-discover-manifest.ndjson")).containsExactly("SHOP-TC-UNIT-0012");
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1598")
        @Test
        @DisplayName("the init script gives projects whose paths differ only in the case of a letter a file each")
        void projectPathsThatDifferOnlyInCaseStayApart() throws IOException {
            assertThat(caseIds("_lib-manifest.ndjson")).containsExactly("SHOP-TC-UNIT-0021");
            assertThat(caseIds("_Lib~2-manifest.ndjson")).containsExactly("SHOP-TC-UNIT-0022");
        }

        private static List<String> caseIds(String file) throws IOException {
            assertThat(project.resolve(OUT + file)).as("written file").isRegularFile();
            return GradleScriptsDiscoveryTest.caseIds(Files.readString(project.resolve(OUT + file), StandardCharsets.UTF_8));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1600")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("a test task created after its project is evaluated fails the build instead of running without the adapter")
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
        assertThat(result.log()).contains("lateTest was created after its project was evaluated");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1684")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("both scripts serve a build with isolated projects, in which no project may reach into another one")
    void theScriptsServeIsolatedProjects(Script script, @TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = copyOf(script, project);
        write(project.resolve("settings.gradle"), "rootProject.name = 'fixture'\ninclude 'a', 'b'\n");
        for (String module : List.of("a", "b")) {
            write(project.resolve(module + "/build.gradle"), "plugins { id 'java' }\n" + script.buildScriptLine(scriptFile));
        }

        Result result = build(project, script, scriptFile, adapterJar(), "--isolated-projects", "--dry-run", "test",
                "veridgerDiscoverTests");

        assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isZero();
        assertThat(result.log()).contains(":a:veridgerJoinTestFiles", ":b:veridgerJoinTestFiles", ":a:veridgerDiscoverTestCases",
                ":b:veridgerDiscoverTestCases");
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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEW-d22-1")
    @Test
    @DisplayName("veridgerDiscoverTests of a project with source sets and no test task is skipped and writes no manifest")
    void aProjectWithoutATestTaskHasNoManifest(@TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = copyOf(Script.APPLY_FROM, project);
        write(project.resolve("settings.gradle"), "rootProject.name = 'fixture'\n");
        write(project.resolve("build.gradle"), "plugins { id 'java-base' }\n" + Script.APPLY_FROM.buildScriptLine(scriptFile));

        Result result = build(project, Script.APPLY_FROM, scriptFile, adapterJar(), "veridgerDiscoverTests");

        assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isZero();
        assertThat(project.resolve(Script.APPLY_FROM.output("test", "manifest.ndjson"))).doesNotExist();
    }

    /** Stands for the installed ledger-cli: prints its arguments, and refuses a file that says so. */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    static final class FakeCli {
        static void main(String[] args) throws IOException {
            IO.println("CLI " + String.join(" ", args));
            System.exit(Files.readString(Path.of(args[2]), StandardCharsets.UTF_8).contains("refused") ? 1 : 0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1660")
    @Test
    @DisplayName("veridgerSend checks every file for the ledger with the installed ledger-cli, and sends the one file that a saved "
            + "answer of the ledger is about, without a word of its ticket")
    void oneCommandChecksAndSendsTheFiles(@TempDir Path project) throws IOException, InterruptedException {
        write(project.resolve("settings.gradle"), "rootProject.name = 'fixture'\n");
        write(project.resolve("build.gradle"), """
                buildscript { dependencies { classpath files('%s') } }
                apply plugin: org.veridger.gradle.VeridgerSendPlugin
                """.formatted(slashes(Path.of(System.getProperty("veridger.build.logic")))));
        Path files = project.resolve("build/veridger");
        Path manifest = files.resolve("java-manifest.ndjson");
        Path results = files.resolve("java-results.ndjson");
        write(manifest, "the tests\n");
        write(results, "the results\n");
        // the answer also tells of another file, which it is not about
        write(project.resolve("staging.json"), "{\"upload\":{\"sha256\":\"%s\",\"ticket\":\"SECRET.TICKET\"},\"manifest\":\"%s\"}"
                .formatted(Sha256Hex.of(Files.readAllBytes(results)), Sha256Hex.of(Files.readAllBytes(manifest))));

        Result plan = send(project);
        assertThat(plan.exit()).as("exit of the check:%n%s", plan.log()).isZero();
        assertThat(cliCalls(plan)).containsExactly("CLI tests-sync plan " + manifest, "CLI tests-upload plan " + results);
        assertThat(plan.log()).contains("not written by a run: " + files.resolve("js-results.ndjson"));

        Result sent = send(project, "-Pveridger.staging=staging.json");
        assertThat(sent.exit()).as("exit of the transfer:%n%s", sent.log()).isZero();
        assertThat(cliCalls(sent)).containsExactly(
                "CLI tests-upload send " + results + " --staging=" + project.resolve("staging.json"));
        assertThat(sent.log()).doesNotContain("SECRET");

        write(project.resolve("cut.json"), "{\"upload\":{\"ticket\":\"SECRET.TICKET\",");
        Result cut = send(project, "-Pveridger.staging=cut.json");
        assertThat(cut.exit()).as("exit for an answer that was cut off:%n%s", cut.log()).isNotZero();
        assertThat(cut.log()).contains("the answer of the ledger is no JSON").doesNotContain("SECRET");
        assertThat(cliCalls(cut)).isEmpty();

        write(results, "refused\n");
        Result other = send(project, "-Pveridger.staging=staging.json");
        assertThat(other.exit()).as("exit for a file written after the answer:%n%s", other.log()).isNotZero();
        assertThat(cliCalls(other)).isEmpty();
        Result refused = send(project);
        assertThat(refused.exit()).as("exit when ledger-cli refuses a file:%n%s", refused.log()).isNotZero();
        assertThat(refused.log()).contains("ledger-cli tests-upload refused " + results);
    }

    private static List<String> cliCalls(Result build) {
        return build.log().lines().filter(line -> line.startsWith("CLI ")).toList();
    }

    /** Runs veridgerSend with a jar that starts {@link FakeCli}. */
    private static Result send(Path project, String... arguments) throws IOException, InterruptedException {
        Path jar = project.resolve("ledger-cli.jar");
        if (Files.notExists(jar)) {
            Manifest manifest = new Manifest();
            manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, FakeCli.class.getName());
            String entry = FakeCli.class.getName().replace('.', '/') + ".class";
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest);
                    InputStream in = Objects.requireNonNull(FakeCli.class.getClassLoader().getResourceAsStream(entry))) {
                out.putNextEntry(new JarEntry(entry));
                in.transferTo(out);
            }
        }
        List<String> command = new ArrayList<>(List.of("--daemon", "-Dorg.gradle.daemon.idletimeout=" + DAEMON_IDLE_MILLIS,
                "--offline", "--no-watch-fs", "--configuration-cache", "--project-dir", project.toString(), "veridgerSend",
                "-Pveridger.cli=ledger-cli.jar"));
        command.addAll(List.of(arguments));
        return launch(command);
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
        Path log = Files.createTempFile(shared, "gradle", ".log");
        Process build = new ProcessBuilder(command).directory(shared.toFile()).redirectErrorStream(true)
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
        Path scriptFile = copyOf(script, project);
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

    /** Puts a copy of the script into the project. */
    private static Path copyOf(Script script, Path project) throws IOException {
        Path scriptFile = project.resolve("scripts").resolve(script.fileName);
        Files.createDirectories(scriptFile.getParent());
        return Files.copy(REPOSITORY.resolve("adapters/gradle").resolve(script.fileName), scriptFile);
    }

    /** Writes the class {@code p.<name>Test} of src/test with one test of the kind UNIT, which has the number and the body. */
    private static void writeTestClass(Path project, String name, String caseId, String body) throws IOException {
        write(project.resolve("src/test/java/p/" + name + "Test.java"), """
                package p;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;
                @VeridgerKind("UNIT")
                class %sTest {
                    @Test @VeridgerCase("%s") void one() { %s }
                }
                """.formatted(name, caseId, body));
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

    private static List<String> caseIds(String text) {
        return CASE_ID.matcher(text).results().map(MatchResult::group).toList();
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static String slashes(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }
}
