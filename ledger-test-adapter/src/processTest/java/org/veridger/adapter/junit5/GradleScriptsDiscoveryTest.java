// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.attestation.Sha256Hex;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.Waits;

/**
 * The Gradle scripts of the adapter (adapters/gradle) run by a real Gradle build on a project with two test tasks: {@code test}
 * (src/test, tag {@code slow} excluded) and {@code integrationTest} (src/integrationTest, its own classes and class path, tag
 * {@code fixture} excluded). The scripts add no task: the test tasks leave the files of their JVMs in parts folders, and
 * {@link VeridgerRunParts} joins them as {@code ledger-cli tests-join} does.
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

    /** How a script is applied. */
    @RequiredArgsConstructor
    enum Script {
        INIT("veridger-init.gradle") {
            @Override
            String buildScriptLine(Path script) {
                return "";
            }

            @Override
            List<String> arguments(Path script) {
                return List.of("--init-script", script.toString());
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
        };

        final String fileName;

        abstract String buildScriptLine(Path script);

        abstract List<String> arguments(Path script);
    }

    /**
     * What three builds of one project leave behind, for each script, with the configuration cache. A task is registered after
     * the projects are evaluated, one test fails, and the second build has nothing that changed. The third one asks for the list
     * of the tests alone. The scripts share no code, so each of them is run.
     */
    @Nested
    @ParameterizedClass
    @EnumSource(Script.class)
    @RequiredArgsConstructor
    class OneProjectBuiltAgain {

        private static final String[] BUILD = { "--configuration-cache", "--continue", "test", "integrationTest", "lateTest",
                "-Pveridger.suite=backend", "-Pveridger.variant=ubuntu" };

        /**
         * What the builds left behind: the joined files and the names of the part files after each build.
         *
         * @param first     the joined lines of the results of the first build
         * @param manifest  the joined manifest of the first build
         * @param firstRun  the names of the part files of the first build
         * @param secondRun the names of the part files of the second build
         * @param secondLog the output of the second build
         * @param listed    the joined manifest of the third build, which only lists the tests
         * @param listedFiles the names of the part files of the third build
         */
        private record Builds(String first, String manifest, List<String> firstRun, List<String> secondRun, String secondLog,
                String listed, List<String> listedFiles) {
        }

        private static final Map<Script, Builds> BUILDS = new ConcurrentHashMap<>();

        private final Script script;

        /** The first test of a script builds its project, the others wait for it; the scripts do not wait for each other. */
        @BeforeEach
        void buildOnce() throws IOException, InterruptedException {
            synchronized (script) {
                if (!BUILDS.containsKey(script)) {
                    BUILDS.put(script, buildThreeTimes(script));
                }
            }
        }

        private static Builds buildThreeTimes(Script script) throws IOException, InterruptedException {
            Path project = Files.createDirectory(shared.resolve(script.name()));
            Path scriptFile = fixture(project, script);
            Files.writeString(project.resolve("build.gradle"), """
                    test { maxParallelForks = 2; forkEvery = 1 }
                    gradle.projectsEvaluated {
                        tasks.register('lateTest', Test) {
                            testClassesDirs = sourceSets.test.output.classesDirs
                            classpath = sourceSets.test.runtimeClasspath
                            useJUnitPlatform { includeTags 'slow' }
                        }
                    }
                    """, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            writeFailingTestClass(project);

            Result first = build(project, script, scriptFile, adapterJar(), BUILD);
            assertThat(first.exit()).as("exit of the first build:%n%s", first.log()).isNotZero();
            List<String> firstRun = partFiles(project);
            Path results = project.resolve("build/joined-results.ndjson");
            Path manifest = project.resolve("build/joined-manifest.ndjson");
            VeridgerRunParts.join(List.of(partsOf(project)), manifest, results, "veridger-gradle-adapter");
            String firstResults = Files.readString(results, StandardCharsets.UTF_8);
            String firstManifest = Files.readString(manifest, StandardCharsets.UTF_8);
            Files.writeString(Files.createDirectories(partsOf(project).resolve("other")).resolve("kept.txt"), "kept");

            Result second = build(project, script, scriptFile, adapterJar(), BUILD);
            assertThat(second.exit()).as("exit of the second build:%n%s", second.log()).isNotZero();
            List<String> secondRun = partFiles(project);

            Result listing = build(project, script, scriptFile, adapterJar(), "--configuration-cache", "test", "integrationTest",
                    "lateTest", "-Pveridger.discover=true");
            assertThat(listing.exit()).as("exit of the listing build:%n%s", listing.log()).isZero();
            Path listed = project.resolve("build/listed-manifest.ndjson");
            VeridgerRunParts.join(List.of(partsOf(project)), listed, null, "veridger-gradle-adapter");

            return new Builds(firstResults, firstManifest, firstRun, secondRun, second.log(),
                    Files.readString(listed, StandardCharsets.UTF_8), partFiles(project));
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1719")
        @Test
        @DisplayName("every test task carries the adapter and the settings, and leaves the files of its JVMs, also a task that is "
                + "registered late and also when a test failed")
        void everyTestTaskLeavesItsParts() {
            assertThat(caseIds(builds().first())).containsExactlyInAnyOrder("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002",
                    "SHOP-TC-UNIT-0012", "SHOP-TC-INT-0001");
            assertThat(builds().first()).contains("\"suite\":\"backend\",\"variant\":\"ubuntu\"");
            assertThat(builds().manifest()).contains("\"tool\":\"veridger-gradle-adapter\"")
                    .contains("\"path\":\"src/integrationTest/java/p/WideTest.java\"");
            assertThat(builds().firstRun()).anyMatch(name -> name.startsWith("lateTest/"));
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1720")
        @Test
        @DisplayName("a build that reuses the configuration cache and changes nothing runs the tests again, under a new run name")
        void everyBuildRunsTheTestsUnderANewName() {
            assertThat(builds().secondLog()).contains("Reusing configuration cache");
            assertThat(runsOf(builds().secondRun())).hasSize(1).doesNotContainAnyElementsOf(runsOf(builds().firstRun()));
            assertThat(builds().secondRun()).extracting(name -> name.substring(0, name.indexOf('/')))
                    .contains("test", "integrationTest", "lateTest");
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1721")
        @Test
        @DisplayName("a build that asks for the list runs no test and leaves the list, with no result")
        void theListingBuildWritesNoResult() {
            assertThat(caseIds(builds().listed())).contains("SHOP-TC-UNIT-0001", "SHOP-TC-INT-0001");
            assertThat(builds().listedFiles()).isNotEmpty().noneMatch(name -> name.endsWith(VeridgerRunParts.RESULTS));
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1722")
        @Test
        @DisplayName("a test task empties its own parts folder before it runs, and no other one")
        void aTaskEmptiesOnlyItsOwnFolder() {
            assertThat(builds().listedFiles()).contains("other/kept.txt");
            assertThat(runsOf(builds().listedFiles())).hasSize(1);
        }

        private Builds builds() {
            return Objects.requireNonNull(BUILDS.get(script));
        }

        private static Path partsOf(Path project) {
            return project.resolve("build/veridger/parts");
        }

        /** The files below the parts folder of the project, as folder/name. */
        private static List<String> partFiles(Path project) throws IOException {
            try (Stream<Path> files = Files.walk(partsOf(project))) {
                return files.filter(Files::isRegularFile)
                        .map(file -> partsOf(project).relativize(file).toString().replace('\\', '/')).sorted().toList();
            }
        }

        private static List<String> runsOf(List<String> files) {
            return files.stream().filter(name -> name.contains("~"))
                    .map(name -> name.substring(name.indexOf('/') + 1, name.indexOf('~'))).distinct().toList();
        }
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

        Result result = build(project, script, scriptFile, adapterJar(), "-Dorg.gradle.unsafe.isolated-projects=true",
                "--dry-run", "test");

        assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isZero();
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
        assertThat(project.resolve("build/veridger/parts")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1749")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("while another process holds the parts folder, a build fails and says so, and leaves the files in it")
    void aBuildLeavesThePartsThatAnotherProcessHolds(Script script, @TempDir Path project)
            throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);
        Path kept = project.resolve("build/veridger/parts/test/kept.txt");
        write(kept, "kept");

        try (FileChannel channel = FileChannel.open(project.resolve("build/veridger/parts.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE); FileLock _ = channel.lock()) {
            Result result = build(project, script, scriptFile, adapterJar(), "test");

            assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isNotZero();
            assertThat(result.log()).contains("another build is writing the test results");
        }
        assertThat(kept).hasContent("kept");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1757")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("a build whose parts folder of a task is a link fails and says so, and leaves the files behind the link")
    void aBuildEmptiesNoFolderBehindALink(Script script, @TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);
        Path elsewhere = project.resolve("elsewhere");
        write(elsewhere.resolve("kept.txt"), "kept");
        Path parts = Files.createDirectories(project.resolve("build/veridger/parts"));
        DirectoryLinks.createDirectoryLink(parts.resolve("test"), elsewhere);

        Result result = build(project, script, scriptFile, adapterJar(), "test");

        assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isNotZero();
        assertThat(result.log()).contains("is a link");
        assertThat(elsewhere.resolve("kept.txt")).hasContent("kept");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWA04")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("a build whose parts folder or the folder above it is a link fails and says so, and makes and removes nothing "
            + "behind the link")
    void aBuildMakesNothingBehindALinkAboveTheTask(Script script, @TempDir Path root) throws IOException, InterruptedException {
        // the folder that is a link, and the file that stands behind it
        Map<String, String> links = Map.of("build/veridger", "parts/test/kept.txt", "build/veridger/parts", "kept.txt");
        for (Map.Entry<String, String> each : links.entrySet()) {
            Path project = Files.createDirectory(root.resolve(each.getKey().replace('/', '-')));
            Path scriptFile = fixture(project, script);
            Path elsewhere = project.resolve("elsewhere");
            write(elsewhere.resolve(each.getValue()), "kept");
            List<Path> before = tree(elsewhere);
            Path link = project.resolve(each.getKey());
            Files.createDirectories(link.getParent());
            DirectoryLinks.createDirectoryLink(link, elsewhere);

            Result result = build(project, script, scriptFile, adapterJar(), "test");

            assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isNotZero();
            assertThat(result.log()).contains("is a link");
            assertThat(tree(elsewhere)).isEqualTo(before);
            assertThat(elsewhere.resolve(each.getValue())).hasContent("kept");
        }
    }

    /** The folder and all below it. */
    private static List<Path> tree(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            return paths.sorted().toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1758")
    @ParameterizedTest
    @EnumSource(Script.class)
    @DisplayName("while the daemon of the build itself holds the parts folder, a build fails and says so")
    void aBuildFailsForALockOfItsOwnDaemon(Script script, @TempDir Path project) throws IOException, InterruptedException {
        Path scriptFile = fixture(project, script);
        // the lock of another build that runs in the same daemon; the daemon lives on, so the build releases it at its end
        Files.writeString(project.resolve("build.gradle"), """
                def lockFile = file('build/veridger/parts.lock')
                lockFile.parentFile.mkdirs()
                def other = java.nio.channels.FileChannel.open(lockFile.toPath(), java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.WRITE)
                other.lock()
                tasks.register('releaseParts') { doLast { other.close() } }
                tasks.named('test') { finalizedBy 'releaseParts' }
                """, StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        Result result = build(project, script, scriptFile, adapterJar(), "test");

        assertThat(result.exit()).as("exit of the fixture build:%n%s", result.log()).isNotZero();
        assertThat(result.log()).contains("another build is writing the test results");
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
        // the builds are in the folder of this run of the class: a later run builds them again
        OneProjectBuiltAgain.BUILDS.clear();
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

    /** Writes the class {@code p.FailingTest} of src/test with one test of the kind UNIT, which fails. */
    private static void writeFailingTestClass(Path project) throws IOException {
        write(project.resolve("src/test/java/p/FailingTest.java"), """
                package p;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;
                @VeridgerKind("UNIT")
                class FailingTest {
                    @Test @VeridgerCase("SHOP-TC-UNIT-0012") void one() { throw new AssertionError("broken"); }
                }
                """);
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
