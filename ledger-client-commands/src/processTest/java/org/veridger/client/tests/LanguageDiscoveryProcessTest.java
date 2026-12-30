// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.tests.LanguageDiscovery.Discovery;
import org.veridger.client.tests.LanguageDiscovery.Run;
import org.veridger.commandline.testing.Calls;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;
import tools.jackson.databind.JsonNode;

/** The runs of the discoverers: what they are given, how much of what they print is read, and how a run that hangs is ended. */
@VeridgerKind("CLI")
class LanguageDiscoveryProcessTest {

    private static final String TREE = """
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.StandardOpenOption;

            public class Tree {
                public static void main(String[] args) throws Exception {
                    switch (args[0]) {
                        case "parent" -> {
                            Process child = new ProcessBuilder(args[2], "-cp", args[3], "Tree", "child").start();
                            Files.writeString(Path.of(args[1]), child.pid() + "\\n", StandardOpenOption.CREATE,
                                    StandardOpenOption.APPEND);
                            Thread.sleep(600_000);
                        }
                        case "leaver" -> {
                            Process child = new ProcessBuilder(args[2], "-cp", args[3], "Tree", "child").start();
                            Files.writeString(Path.of(args[1]), child.pid() + "\\n");
                        }
                        case "child" -> Thread.sleep(600_000);
                        case "variables" -> System.out.print(System.getenv("OF_THE_CALL") + " " + System.getenv("PATH"));
                        default -> {
                            String line = "x".repeat(1023) + "\\n";
                            for (int i = 0; i < 1100; i++) {
                                System.out.print(line);
                                System.err.writeBytes(line.replace('x', '\\uac00').getBytes(StandardCharsets.UTF_8));
                            }
                        }
                    }
                }
            }
            """;

    @TempDir
    Path dir;

    private Path classes() throws IOException {
        Path source = dir.resolve("Tree.java");
        if (!Files.exists(source)) {
            Files.copy(new ByteArrayInputStream(TREE.getBytes(StandardCharsets.UTF_8)), source);
            int compiled = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", dir.toString(), source.toString());
            assertThat(compiled).as("the test program compiles").isZero();
        }
        return dir;
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1586")
    @Test
    @DisplayName("of a run that prints far more than it may, only the first bytes of its output and of its errors are read, and the errors say that they were cut, however many bytes a character has")
    void onlyTheHeadOfTheOutputIsRead() throws IOException {
        Path work = Files.createDirectories(dir.resolve("work"));

        Run run = LanguageDiscovery.run(List.of(java(), "-cp", classes().toString(), "Tree", "noisy"), work,
                Duration.ofMinutes(2), Calls.silent().variables());

        assertThat(run.timedOut()).isFalse();
        assertThat(run.exit()).isZero();
        assertThat(run.output().text()).hasSize(LanguageDiscovery.MAX_STREAM_BYTES);
        assertThat(run.errors().text()).as("three bytes a character").hasSizeLessThan(LanguageDiscovery.MAX_STREAM_BYTES / 2);
        assertThat(run.errorText()).as("a text that was cut says so").endsWith("[...]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1629")
    @Test
    @DisplayName("a run gets the variables of the call and none of this process")
    void aRunGetsTheVariablesOfTheCall() throws IOException {
        Path work = Files.createDirectories(dir.resolve("work"));

        Run run = LanguageDiscovery.run(List.of(java(), "-cp", classes().toString(), "Tree", "variables"), work,
                Duration.ofMinutes(2), Map.of("OF_THE_CALL", "given"));

        assertThat(run.output().text()).isEqualTo("given null");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1587")
    @Test
    @DisplayName("a run that outlives its time is ended with the process it started, not only the process it is")
    void aRunThatHangsIsEndedWithItsChildren() throws Exception {
        Path work = Files.createDirectories(dir.resolve("work"));
        Path pidFile = dir.resolve("child.pid");
        List<String> parent = List.of(java(), "-cp", classes().toString(), "Tree", "parent", pidFile.toString(), java(),
                classes().toString());
        try (ChildProcesses children = new ChildProcesses()) {
            // a run whose time is over before the parent has started its child shows nothing yet: a slow machine gets more time
            Duration time = Duration.ofSeconds(1);
            do {
                time = time.multipliedBy(2);
                assertThat(LanguageDiscovery.run(parent, work, time, Calls.silent().variables()).timedOut()).isTrue();
            } while (!isWritten(pidFile) && time.compareTo(Duration.ofMinutes(1)) < 0);

            assertThat(pidFile).as("the parent started its child before its time ran out").isNotEmptyFile();
            List<Long> started = ids(pidFile);
            started.forEach(children::track);
            assertThat(started).as("the children of every run are ended")
                    .noneMatch(id -> ProcessHandle.of(id).filter(ProcessHandle::isAlive).isPresent());
        }
    }

    private static List<Long> ids(Path file) throws IOException {
        return Files.readAllLines(file).stream().map(Long::valueOf).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWD07")
    @Test
    @DisplayName("a process that a run leaves behind when it ends by itself is ended, where the system still names it")
    void aLeftoverOfARunThatEndedIsEnded() throws Exception {
        Path work = Files.createDirectories(dir.resolve("work"));
        Path pidFile = dir.resolve("child.pid");
        List<String> leaver = List.of(java(), "-cp", classes().toString(), "Tree", "leaver", pidFile.toString(), java(),
                classes().toString());
        try (ChildProcesses children = new ChildProcesses()) {
            // whether a child can be found once its parent has ended is up to the system: asked of one started the same way
            Process probe = new ProcessBuilder(leaver).directory(work.toFile()).start();
            assertThat(probe.waitFor(Waits.STUCK)).isTrue();
            ids(pidFile).forEach(children::track);
            boolean named = probe.toHandle().descendants().findAny().isPresent();
            assumeTrue(named, "the system does not name the child of an ended process");

            Run run = LanguageDiscovery.run(leaver, work, Waits.STUCK, Calls.silent().variables());

            assertThat(run.exit()).isZero();
            List<Long> started = ids(pidFile);
            started.forEach(children::track);
            assertThat(started).noneMatch(id -> ProcessHandle.of(id).filter(ProcessHandle::isAlive).isPresent());
        }
    }

    private static boolean isWritten(Path file) throws IOException {
        return Files.isRegularFile(file) && Files.size(file) > 0;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1588")
    @Test
    @DisplayName("the list of files reaches the discoverer as written: each path ends with a NUL, so a line break or an edge space stays in the name")
    void theListOfFilesKeepsEveryCharacterOfAName() throws Exception {
        assertThat(LanguageDiscovery.fileList(List.of(Path.of(" a b"), Path.of("c"))))
                .isEqualTo(" a b\0c\0".getBytes(StandardCharsets.UTF_8));

        Path root = Files.createDirectories(dir.resolve("root"));
        // a leading space, which every file system the product runs on allows in a name and a trimmed list loses
        Path odd = Files.writeString(root.resolve(" leading space.test.js"),
                "veridgerKind('UNIT');\ntest('odd name', () => {});\n", StandardCharsets.UTF_8);

        Discovery found = new LanguageDiscovery(Duration.ofMinutes(2), LanguageDiscovery.Tool::commands)
                .discover(SourceScanLanguage.JS, List.of(odd), root, null, Calls.silent().variables());

        assertThat(found.refusal()).isNull();
        assertThat(found.tests()).extracting(TestLine::name).singleElement().asString().endsWith("leading space.test.js > odd name");
    }

    /** Writes the sources of an entry of the vectors into a folder of its own and discovers their tests. */
    private Discovery discover(LanguageDiscovery discovery, SourceScanLanguage language, JsonNode entry) throws IOException {
        Path root = Files.createTempDirectory(dir, "vector-");
        List<Path> files = new ArrayList<>();
        for (JsonNode file : entry.required("files")) {
            Path source = root.resolve(file.required("path").asString());
            Files.createDirectories(source.getParent());
            files.add(Files.writeString(source, file.required("source").asString(), StandardCharsets.UTF_8));
        }
        return discovery.discover(language, files, root, null, Calls.silent().variables());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1589")
    @Test
    @DisplayName("the JS and Python sources of the contract vectors give, through the discoverers tests-scan runs, the tests, kinds and "
            + "numbers the contract names, and a refused one names its problem")
    void theDiscoverersFollowTheVectors() throws Exception {
        JsonNode sources = ManifestContractVectorsTest.vectors().required("sources");
        LanguageDiscovery discovery = new LanguageDiscovery(Duration.ofMinutes(2), LanguageDiscovery.Tool::commands);
        for (SourceScanLanguage language : List.of(SourceScanLanguage.JS, SourceScanLanguage.PYTHON)) {
            for (JsonNode entry : sources.required(language.token())) {
                String title = entry.required("name").asString();
                Discovery found = discover(discovery, language, entry);
                assertThat(found.refusal()).as(title).isNull();
                assertThat(found.tests().stream().map(test ->
                        ManifestContractVectorsTest.describe(test.name(), test.caseKind(), test.caseIds()))).as(title)
                        .containsExactlyElementsOf(ManifestContractVectorsTest.expectedTests(entry));
            }
            // the adapter of the language checks that the discoverer refuses each of them; here one shows that tests-scan is told
            JsonNode refused = sources.required("refused").required(language.token()).required(0);
            assertThat(discover(discovery, language, refused).refusal()).as(refused.required("why").asString())
                    .contains(ManifestContractVectorsTest.texts(refused.required("mentions")));
        }
    }
}
