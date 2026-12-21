// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.cli.tests.LanguageDiscovery.Run;
import org.veridger.cli.tests.ScannedTestCase.SourceScanLanguage;
import tools.jackson.databind.JsonNode;

/** The runs of the discoverers: what they are given, how much of what they print is read, and how a run that hangs is ended. */
class LanguageDiscoveryProcessTest {

    private static final String TREE = """
            import java.nio.file.Files;
            import java.nio.file.Path;

            public class Tree {
                public static void main(String[] args) throws Exception {
                    switch (args[0]) {
                        case "parent" -> {
                            Process child = new ProcessBuilder(args[2], "-cp", args[3], "Tree", "child").start();
                            Files.writeString(Path.of(args[1]), Long.toString(child.pid()));
                            Thread.sleep(600_000);
                        }
                        case "child" -> Thread.sleep(600_000);
                        default -> {
                            String line = "x".repeat(1023) + "\\n";
                            for (int i = 0; i < 200; i++) {
                                System.out.print(line);
                                System.err.print(line);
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

    @Test
    @DisplayName("of a run that prints far more than it may, only the first bytes of its output and of its errors are read")
    void onlyTheHeadOfTheOutputIsRead() throws IOException {
        Path work = Files.createDirectories(dir.resolve("work"));

        Run run = LanguageDiscovery.run(List.of(java(), "-cp", classes().toString(), "Tree", "noisy"), work,
                Duration.ofMinutes(2));

        assertThat(run.timedOut()).isFalse();
        assertThat(run.exit()).isZero();
        assertThat(run.output()).hasSize(LanguageDiscovery.MAX_STREAM_BYTES);
        assertThat(run.errors()).hasSize(LanguageDiscovery.MAX_STREAM_BYTES);
    }

    @Test
    @DisplayName("a run that outlives its time is ended with the process it started, not only the process it is")
    void aRunThatHangsIsEndedWithItsChildren() throws Exception {
        Path work = Files.createDirectories(dir.resolve("work"));
        Path pidFile = dir.resolve("child.pid");
        Optional<ProcessHandle> child = Optional.empty();
        try {
            Run run = LanguageDiscovery.run(List.of(java(), "-cp", classes().toString(), "Tree", "parent",
                    pidFile.toString(), java(), classes().toString()), work, Duration.ofSeconds(10));

            assertThat(run.timedOut()).isTrue();
            assertThat(pidFile).as("the parent started its child before its time ran out").isRegularFile();
            child = ProcessHandle.of(Long.parseLong(Files.readString(pidFile).strip()));
            assertThat(child.filter(ProcessHandle::isAlive)).as("the child of the run is ended").isEmpty();
        } finally {
            child.filter(ProcessHandle::isAlive).ifPresent(ProcessHandle::destroyForcibly);
        }
    }

    @Test
    @DisplayName("the list of files reaches the discoverer as written: each path ends with a NUL, so a line break or an edge space stays in the name")
    void theListOfFilesKeepsEveryCharacterOfAName() throws Exception {
        assertThat(LanguageDiscovery.fileList(List.of(Path.of(" a b"), Path.of("c"))))
                .isEqualTo(" a b\0c\0".getBytes(StandardCharsets.UTF_8));

        Path root = Files.createDirectories(dir.resolve("root"));
        Files.writeString(root.resolve("veridger-test-kinds.txt"), "** = UNIT\n", StandardCharsets.UTF_8);
        // a leading space, which every file system the product runs on allows in a name and a trimmed list loses
        Path odd = Files.writeString(root.resolve(" leading space.test.js"), "test('odd name', () => {});\n",
                StandardCharsets.UTF_8);

        List<CaseLine> cases = new LanguageDiscovery(Duration.ofMinutes(2)).discover(SourceScanLanguage.JS, List.of(odd), root,
                null);

        assertThat(cases).extracting(c -> c.testRef().value()).containsExactly("odd name");
    }

    @Test
    @DisplayName("the JS and Python sources of the contract vectors give, through the discoverers tests-scan runs, the test_ref and the case_kind the contract names")
    void theDiscoverersNameTheCasesOfTheVectors() throws Exception {
        JsonNode testRefs = ManifestContractVectorsTest.vectors().get("testRefs");
        LanguageDiscovery discovery = new LanguageDiscovery(Duration.ofMinutes(2));
        int checked = 0;
        for (SourceScanLanguage language : List.of(SourceScanLanguage.JS, SourceScanLanguage.PYTHON)) {
            for (JsonNode entry : testRefs.get(language == SourceScanLanguage.JS ? "js" : "python")) {
                Path root = Files.createTempDirectory(dir, "vector-");
                Files.writeString(root.resolve("veridger-test-kinds.txt"), testRefs.get("kindMap").asString(),
                        StandardCharsets.UTF_8);
                Path source = root.resolve(entry.get("path").asString());
                Files.createDirectories(source.getParent());
                Files.writeString(source, entry.get("source").asString(), StandardCharsets.UTF_8);

                List<String> found = discovery.discover(language, List.of(source), root, null).stream()
                        .map(ManifestContractVectorsTest::describe).toList();

                assertThat(found).as(entry.get("name").asString())
                        .containsExactlyElementsOf(ManifestContractVectorsTest.expectedCases(entry));
                checked += found.size();
            }
        }
        assertThat(checked).isGreaterThanOrEqualTo(11);
    }
}
