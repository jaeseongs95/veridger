// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.HostShells;

/**
 * The Maven profiles and wrappers of adapters/maven with a real Maven, its real Surefire and exec plugins and the packaged adapter
 * on a fixture project. The build lays out the Maven distribution and an offline repository (maven-test-repository.txt); a host
 * without them fails the test. Maven runs offline and reads no file of the user: its settings files, its home folder and the
 * repository that it writes to are in the folder of the test. Each run is one start of Maven, so a test checks all it can on it.
 */
@VeridgerKind("CLI")
@Execution(ExecutionMode.CONCURRENT)
class MavenProfileProcessTest {

    /** The versions of JUnit of the fixture project; their files are in maven-test-repository.txt. */
    private static final String JUNIT = "6.0.3";
    private static final String JUNIT_5 = "5.9.3";
    /** Surefire of a project whose default execution has tags of its own, beside an execution that writes files of its own. */
    private static final String TWO_EXECUTIONS = """
            <executions>
              <execution><id>default-test</id><configuration><groups>slow</groups></configuration></execution>
              <execution><id>slow-tests</id><phase>test</phase><goals><goal>test</goal></goals><configuration>
                <groups>slow</groups>
                <!-- Files of its own: the ones that the wrapper names belong to default-test. -->
                <promoteUserPropertiesToSystemProperties>false</promoteUserPropertiesToSystemProperties>
                <systemPropertyVariables>
                  <veridger.manifest.out>${project.build.directory}/slow-manifest.ndjson</veridger.manifest.out>
                  <veridger.results.out>${project.build.directory}/slow-results.ndjson</veridger.results.out>
                </systemPropertyVariables>
              </configuration></execution>
            </executions>
            """;
    private static final Pattern ADAPTER_VERSION = Pattern.compile("<veridger\\.adapter\\.version>([^<]+)<");
    private static final Pattern CASE_ID = Pattern.compile("SHOP-TC-UNIT-[0-9]{4}");
    /** The numbers of the tests {@code fast} and {@code fastAtTheSecondTry} of the fixture, and of {@code slow}. */
    private static final String[] FAST = {"SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002"};
    private static final String SLOW = "SHOP-TC-UNIT-0003";

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1602")
    @Test
    @DisplayName("veridger-tests runs a project without a JUnit BOM: the groups property wins over the groups of default-test, an execution with another id keeps its own, and a rerun is one flaky result of two attempts")
    void theTestProfileRunsTheTagsThatItIsGiven() throws Exception {
        Path project = fixture(JUNIT, "", TWO_EXECUTIONS);
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");

        MavenWrapper.Run run = run(MavenWrapper.POSIX, project, manifest, results, "-Pveridger-tests", "-Dgroups=fast",
                "-Dsurefire.rerunFailingTestsCount=1", "-Dveridger.suite=backend", "-Dveridger.variant=ubuntu");

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isZero();
        assertThat(caseIds(results)).containsExactlyInAnyOrder(FAST);
        assertThat(caseIds(manifest)).containsExactlyInAnyOrder(FAST);
        assertThat(Files.readAllLines(results, StandardCharsets.UTF_8)).first().asString()
                .contains("\"suite\":\"backend\",\"variant\":\"ubuntu\"");
        assertThat(line(results, FAST[1])).contains("\"outcome\":\"PASS\"", "\"flaky\":true", "\"attempts\":2");
        assertThat(line(results, FAST[0])).contains("\"outcome\":\"PASS\"").doesNotContain("flaky", "attempts");
        assertThat(caseIds(project.resolve("target/slow-results.ndjson"))).containsExactly(SLOW);
        assertThat(caseIds(project.resolve("target/slow-manifest.ndjson"))).containsExactly(SLOW);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1603")
    @Test
    @DisplayName("without tags on the command line the tags of the project's own Surefire configuration stay, in the run and in the discovery")
    void theDiscoveryListsWhatTheRunExecutes() throws Exception {
        Path project = fixture(JUNIT, "", "<configuration><excludedGroups>slow</excludedGroups></configuration>");
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");

        // The discovery runs after the tests and replaces the manifest that the run of the tests wrote.
        MavenWrapper.Run run = run(MavenWrapper.POWERSHELL, project, manifest, results, "exec:java@veridger-discover",
                "-Pveridger-tests,veridger-discover", "-Dsurefire.rerunFailingTestsCount=1");

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isZero();
        assertThat(Files.readString(manifest, StandardCharsets.UTF_8)).as("the manifest is the one of the discovery")
                .contains("\"tool\":\"veridger-maven-discovery\"").contains("\"suite\":\"junit5\"");
        assertThat(caseIds(manifest)).containsExactlyInAnyOrder(FAST);
        assertThat(caseIds(results)).containsExactlyInAnyOrderElementsOf(caseIds(manifest));
    }

    /** Projects without the JUnit BOM: with JUnit 6, with JUnit 5, and with a launcher that the project declares itself. */
    static Stream<Arguments> projects() {
        return Stream.of(arguments(JUNIT, ""), arguments(JUNIT_5, ""), arguments(JUNIT, """
                <dependency>
                  <groupId>org.junit.platform</groupId><artifactId>junit-platform-launcher</artifactId><version>%s</version>
                  <scope>test</scope>
                </dependency>
                """.formatted(JUNIT)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1604")
    @ParameterizedTest(name = "JUnit {0} {1}")
    @MethodSource("projects")
    @DisplayName("veridger-discover needs no other profile, no JUnit BOM and no launcher of the project, and takes the tags of the command line")
    void theDiscoveryStandsAlone(String junit, String launcher) throws Exception {
        Path project = fixture(junit, launcher, TWO_EXECUTIONS);
        Path console = tmp.resolve("maven.out");
        ProcessBuilder builder = new ProcessBuilder(maven(HostShells.hasCmdExe()).toString(), "exec:java@veridger-discover",
                "-Pveridger-discover", "-DexcludedGroups=slow", "-Dgroups=fast")
                .directory(project.toFile()).redirectErrorStream(true).redirectOutput(console.toFile());
        ChildEnvironment.putAll(builder.environment(), settings());

        int exit;
        try (ChildProcesses children = new ChildProcesses()) {
            exit = children.start(builder).waitFor();
        }

        assertThat(exit).as("exit of Maven:%n%s", Files.readString(console, MavenWrapper.POWERSHELL.outputCharset())).isZero();
        assertThat(caseIds(project.resolve("target/veridger/manifest.ndjson"))).containsExactlyInAnyOrder(FAST);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1703")
    @Test
    @DisplayName("veridger-discover takes excludedGroups of the command line also when no groups stand beside it")
    void theDiscoveryTakesExcludedGroupsAlone() throws Exception {
        Path project = fixture(JUNIT, "", "");
        Path console = tmp.resolve("maven.out");
        ProcessBuilder builder = new ProcessBuilder(maven(HostShells.hasCmdExe()).toString(), "exec:java@veridger-discover",
                "-Pveridger-discover", "-DexcludedGroups=slow")
                .directory(project.toFile()).redirectErrorStream(true).redirectOutput(console.toFile());
        ChildEnvironment.putAll(builder.environment(), settings());

        int exit;
        try (ChildProcesses children = new ChildProcesses()) {
            exit = children.start(builder).waitFor();
        }

        assertThat(exit).as("exit of Maven:%n%s", Files.readString(console, MavenWrapper.POWERSHELL.outputCharset())).isZero();
        assertThat(caseIds(project.resolve("target/veridger/manifest.ndjson"))).containsExactlyInAnyOrder(FAST);
    }

    private MavenWrapper.Run run(MavenWrapper wrapper, Path project, Path manifest, Path results, String... arguments)
            throws IOException, InterruptedException {
        return wrapper.run(project, tmp.resolve("wrapper.out"), maven(wrapper.startsBatchFiles()), manifest, results, settings(),
                arguments);
    }

    private static Path maven(boolean batchFile) {
        Path maven = folder("veridger.maven.home").resolve("bin").resolve(batchFile ? "mvn.cmd" : "mvn");
        assertThat(maven).as("the Maven distribution").isRegularFile();
        return maven;
    }

    private static Map<String, String> settings() {
        // The home folder is relative to the project, for a path with a space would split MAVEN_OPTS.
        return Map.of("JAVA_HOME", System.getProperty("java.home"), "MAVEN_SKIP_RC", "1",
                "MAVEN_OPTS", "-Duser.home=home", "MAVEN_ARGS", "");
    }

    /**
     * A project with compiled tests, the profiles of the adapter, and the options that keep Maven in the folder of the test.
     *
     * @param dependencies the dependencies beside JUnit
     * @param surefire     what the project says of its Surefire plugin
     */
    private Path fixture(String junit, String dependencies, String surefire) throws IOException {
        Path project = Files.createDirectory(tmp.resolve("project"));
        String profiles = Files.readString(Path.of(System.getProperty("veridger.repo.root"), "adapters/maven/veridger-profile.xml"),
                StandardCharsets.UTF_8);
        write(project.resolve("pom.xml"), """
                <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>p</groupId><artifactId>fixture</artifactId><version>1</version>
                <dependencies><dependency>
                  <groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>%s</version><scope>test</scope>
                </dependency>%s</dependencies>
                <build><plugins>
                  <!-- The test compiles the classes itself: the compiler and resources plugins stay out of the repository. -->
                  <plugin><artifactId>maven-resources-plugin</artifactId><executions>
                    <execution><id>default-resources</id><phase>none</phase></execution>
                    <execution><id>default-testResources</id><phase>none</phase></execution>
                  </executions></plugin>
                  <plugin><artifactId>maven-compiler-plugin</artifactId><executions>
                    <execution><id>default-compile</id><phase>none</phase></execution>
                    <execution><id>default-testCompile</id><phase>none</phase></execution>
                  </executions></plugin>
                  <plugin><artifactId>maven-surefire-plugin</artifactId>%s</plugin>
                </plugins></build>
                %s
                </project>
                """.formatted(junit, dependencies, surefire, profiles.substring(profiles.indexOf("<profiles>"))));
        Path source = project.resolve("src/test/java/p/TaggedTest.java");
        write(source, """
                package p;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;
                @VeridgerKind("UNIT")
                class TaggedTest {
                    private static int tries;
                    @Test @Tag("fast") @VeridgerCase("SHOP-TC-UNIT-0001") void fast() { }
                    @Test @Tag("fast") @VeridgerCase("SHOP-TC-UNIT-0002") void fastAtTheSecondTry() {
                        if (tries++ == 0) {
                            throw new AssertionError("the first try");
                        }
                    }
                    @Test @Tag("slow") @VeridgerCase("SHOP-TC-UNIT-0003") void slow() { }
                }
                """);
        compile(source, Files.createDirectories(project.resolve("target/test-classes")));

        Path settings = tmp.resolve("settings.xml");
        write(settings, "<settings/>\n");
        Path repository = tmp.resolve("repository");
        installAdapter(repository, profiles);
        write(project.resolve(".mvn/maven.config"), String.join("\n", "--offline", "--batch-mode", "--settings", settings.toString(),
                "--global-settings", settings.toString(), "-Dmaven.repo.local=" + repository,
                "-Dmaven.repo.local.tail=" + folder("veridger.maven.repository")) + "\n");
        return project;
    }

    /** What install:install-file does with the jar, as the head of the profiles tells the user. */
    private static void installAdapter(Path repository, String profiles) throws IOException {
        Matcher version = ADAPTER_VERSION.matcher(profiles);
        assertThat(version.find()).as("the profiles name the version of the adapter").isTrue();
        String name = "ledger-test-adapter-" + version.group(1);
        Path folder = repository.resolve("org/veridger/ledger-test-adapter").resolve(version.group(1));
        write(folder.resolve(name + ".pom"), """
                <project><modelVersion>4.0.0</modelVersion>
                <groupId>org.veridger</groupId><artifactId>ledger-test-adapter</artifactId><version>%s</version></project>
                """.formatted(version.group(1)));
        Files.copy(folder("veridger.adapter.jar"), folder.resolve(name + ".jar"));
    }

    private static void compile(Path source, Path classes) throws IOException {
        JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "the tests need a JDK");
        StringWriter messages = new StringWriter();
        try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            boolean compiled = compiler.getTask(messages, files, null,
                    List.of("-proc:none", "-d", classes.toString(), "-classpath", System.getProperty("java.class.path")), null,
                    files.getJavaFileObjects(source)).call();
            assertThat(compiled).as("compilation of the fixture:%n%s", messages).isTrue();
        }
    }

    /** The path that the build gives in a system property. */
    private static Path folder(String property) {
        Path path = Path.of(Objects.requireNonNull(System.getProperty(property), property));
        assertThat(path).as(property).exists();
        return path;
    }

    private static List<String> caseIds(Path file) throws IOException {
        return CASE_ID.matcher(Files.readString(file, StandardCharsets.UTF_8)).results().map(MatchResult::group).toList();
    }

    private static String line(Path file, String caseId) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(text -> text.contains(caseId)).findFirst()
                .orElseThrow(() -> new AssertionError("no line of " + caseId + " in " + file));
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }
}
