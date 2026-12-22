// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Maven profiles and wrappers of adapters/maven with a real Maven, its real Surefire and exec plugins and the packaged adapter
 * on a fixture project. The build lays out the Maven distribution and an offline repository (maven-test-repository.txt); a host
 * without them fails the test. Maven runs offline and reads no file of the user: its settings files, its home folder and the
 * repository that it writes to are in the folder of the test. Each run is one start of Maven, so a test checks all it can on it.
 */
class MavenProfileProcessTest {

    /** The version of JUnit of the fixture project; its files are in maven-test-repository.txt. */
    private static final String JUNIT = "6.0.3";
    private static final Pattern ADAPTER_VERSION = Pattern.compile("<veridger\\.adapter\\.version>([^<]+)<");
    private static final Pattern TEST_REF = Pattern.compile("\"test_ref\":\"([^\"]+)\"");
    private static final String[] FAST = {"p.TaggedTest.fast()", "p.TaggedTest.fastAtTheSecondTry()"};
    private static final String SLOW = "p.TaggedTest.slow()";

    @TempDir
    Path tmp;

    @Test
    @DisplayName("veridger-tests runs a project without a JUnit BOM: the groups property wins over the groups of default-test, an execution with another id keeps its own, and a rerun is one flaky result of two attempts")
    void theTestProfileRunsTheTagsThatItIsGiven() throws Exception {
        Path project = fixture("");
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");

        MavenWrapper.Run run = run(MavenWrapper.POSIX, project, manifest, results, "-Pveridger-tests", "-Dgroups=fast",
                "-Dsurefire.rerunFailingTestsCount=1");

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isZero();
        assertThat(refs(results)).containsExactlyInAnyOrder(FAST);
        assertThat(refs(manifest)).containsExactlyInAnyOrder(FAST);
        assertThat(line(results, FAST[1])).contains("\"outcome\":\"PASS\"", "\"flaky\":true", "\"attempts\":2");
        assertThat(line(results, FAST[0])).contains("\"outcome\":\"PASS\"").doesNotContain("flaky", "attempts");
        assertThat(refs(project.resolve("target/slow-results.ndjson"))).containsExactly(SLOW);
        assertThat(refs(project.resolve("target/slow-manifest.ndjson"))).containsExactly(SLOW);
    }

    @Test
    @DisplayName("veridger-discover lists the cases that the run of the same tags executes")
    void theDiscoveryListsWhatTheRunExecutes() throws Exception {
        Path project = fixture("""
                <dependencyManagement><dependencies><dependency>
                  <groupId>org.junit</groupId><artifactId>junit-bom</artifactId><version>%s</version>
                  <type>pom</type><scope>import</scope>
                </dependency></dependencies></dependencyManagement>
                """.formatted(JUNIT));
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");

        // The discovery runs after the tests and replaces the manifest that the run of the tests wrote.
        MavenWrapper.Run run = run(MavenWrapper.POWERSHELL, project, manifest, results, "exec:java@veridger-discover",
                "-Pveridger-tests,veridger-discover", "-Dgroups=fast", "-Dsurefire.rerunFailingTestsCount=1");

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isZero();
        assertThat(Files.readString(manifest, StandardCharsets.UTF_8)).as("the manifest is the one of the discovery")
                .contains("\"tool\":\"veridger-maven-discovery\"");
        assertThat(refs(manifest)).containsExactlyInAnyOrder(FAST);
        assertThat(refs(results)).containsExactlyInAnyOrderElementsOf(refs(manifest));
    }

    private MavenWrapper.Run run(MavenWrapper wrapper, Path project, Path manifest, Path results, String... arguments)
            throws IOException, InterruptedException {
        Path maven = folder("veridger.maven.home").resolve("bin").resolve(wrapper.startsBatchFiles() ? "mvn.cmd" : "mvn");
        assertThat(maven).as("the Maven distribution").isRegularFile();
        // The home folder is relative to the project, for a path with a space would split MAVEN_OPTS.
        Map<String, String> settings = Map.of("JAVA_HOME", System.getProperty("java.home"), "MAVEN_SKIP_RC", "1",
                "MAVEN_OPTS", "-Duser.home=home", "MAVEN_ARGS", "");
        return wrapper.run(project, tmp.resolve("wrapper.out"), maven, manifest, results, settings, arguments);
    }

    /** A project with compiled tests, the profiles of the adapter, and the options that keep Maven in the folder of the test. */
    private Path fixture(String dependencyManagement) throws IOException {
        Path project = Files.createDirectory(tmp.resolve("project"));
        String profiles = Files.readString(Path.of(System.getProperty("veridger.repo.root"), "adapters/maven/veridger-profile.xml"),
                StandardCharsets.UTF_8);
        write(project.resolve("pom.xml"), """
                <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>p</groupId><artifactId>fixture</artifactId><version>1</version>
                %s
                <dependencies><dependency>
                  <groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>%s</version><scope>test</scope>
                </dependency></dependencies>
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
                  <plugin><artifactId>maven-surefire-plugin</artifactId><executions>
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
                  </executions></plugin>
                </plugins></build>
                %s
                </project>
                """.formatted(dependencyManagement, JUNIT, profiles.substring(profiles.indexOf("<profiles>"))));
        write(project.resolve("veridger-test-kinds.txt"), "** = UNIT\n");
        Path source = project.resolve("src/test/java/p/TaggedTest.java");
        write(source, """
                package p;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                class TaggedTest {
                    private static int tries;
                    @Test @Tag("fast") void fast() { }
                    @Test @Tag("fast") void fastAtTheSecondTry() {
                        if (tries++ == 0) {
                            throw new AssertionError("the first try");
                        }
                    }
                    @Test @Tag("slow") void slow() { }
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

    private static List<String> refs(Path file) throws IOException {
        return TEST_REF.matcher(Files.readString(file, StandardCharsets.UTF_8)).results().map(match -> match.group(1)).toList();
    }

    private static String line(Path file, String ref) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(text -> text.contains('"' + ref + '"')).findFirst()
                .orElseThrow(() -> new AssertionError("no line of " + ref + " in " + file));
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }
}
