// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.tests.LanguageDiscovery.Tool;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.testing.Calls;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

@VeridgerKind("UNIT")
class LanguageDiscoveryTest {

    @TempDir
    Path root;

    private Path source(String name, String text) throws Exception {
        Path file = root.resolve(name);
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7663")
    @Test
    @DisplayName("the JS and Python sources are read by the discoverers of their languages, which this program carries")
    void theDiscoverersOfTheLanguagesFindTheTests() throws Exception {
        LanguageDiscovery discovery = new LanguageDiscovery(Duration.ofMinutes(2), Tool::commands);
        Path js = source("cart.test.js", """
                veridgerKind('UNIT');
                describe('Cart', () => { it.each([1, 2])('handles %i', veridgerCase('SHOP-TC-UNIT-0001', () => {})); });
                """);
        Path node = source("node.test.mjs", "import test from 'node:test';\nveridgerKind('INT');\ntest('runs', () => {});\n");
        Path py = source("test_cart.py", """
                import pytest

                pytestmark = veridger_kind('INT')

                @pytest.mark.parametrize('n', [1, 2])
                def test_rows(n):
                    pass
                """);

        LanguageDiscovery.Discovery ofJs = discovery.discover(SourceScanLanguage.JS, List.of(js, node), root, null, Calls.silent().variables());
        LanguageDiscovery.Discovery ofPy = discovery.discover(SourceScanLanguage.PYTHON, List.of(py), root, null, Calls.silent().variables());

        assertThat(ofJs.refusal()).isNull();
        assertThat(ofJs.tests()).containsExactly(
                new TestLine("cart.test.js > Cart > handles %i", "UNIT", List.of("SHOP-TC-UNIT-0001"), "jest", "cart.test.js",
                        false, 2),
                new TestLine("node.test.mjs > runs", "INT", List.of(), "node-test", "node.test.mjs", false, 3));
        assertThat(ofPy.refusal()).isNull();
        assertThat(ofPy.tests()).containsExactly(
                new TestLine("test_cart.test_rows", "INT", List.of(), "pytest", "test_cart.py", false, 2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7664")
    @Test
    @DisplayName("a missing runtime stops the scan with the commands tried")
    void aMissingRuntimeStopsTheScan() throws Exception {
        Path py = source("test_bad.py", "def test_x(:\n    pass\n");
        LanguageDiscovery discovery = new LanguageDiscovery(Duration.ofMinutes(2), Tool::commands);
        Map<String, String> noPython = onThePath(Files.createDirectory(root.resolve("empty")));

        assertThatThrownBy(() -> discovery.discover(SourceScanLanguage.PYTHON, List.of(py), root, null, noPython))
                .isInstanceOfSatisfying(FailureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(ClientErrorCode.TESTS_RUNTIME_MISSING);
                    assertThat(refused.arguments()).containsExactly("python", "python3, python");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7665")
    @Test
    @DisplayName("Python 3.9 is too old to read the sources, and Python 3.10 is taken")
    void theOldestPythonIsTheOneOfTheAdapter() throws Exception {
        Path py = source("test_cart.py", "def test_x():\n    pass\n");

        assertThat(refusalOfPython("309", py)).isEqualTo(ClientErrorCode.TESTS_RUNTIME_MISSING);
        // it is run, and fails only because this stand-in prints its version instead of reading the sources
        assertThat(refusalOfPython("310", py)).isEqualTo(ClientErrorCode.TESTS_DISCOVERY_FAILED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7911")
    @Test
    @DisplayName("the runtime is looked for on the PATH of the call, not on that of this process")
    void theRuntimeIsLookedForOnThePathOfTheCall() throws Exception {
        Path js = source("cart.test.js", "veridgerKind('UNIT');\ntest('a', () => {});\n");
        Map<String, String> elsewhere = onThePath(root);
        LanguageDiscovery discovery = new LanguageDiscovery(Duration.ofMinutes(2), Tool::commands);

        assertThatThrownBy(() -> discovery.discover(SourceScanLanguage.JS, List.of(js), root, null, elsewhere))
                .isInstanceOfSatisfying(FailureException.class,
                        refused -> assertThat(refused.code()).isEqualTo(ClientErrorCode.TESTS_RUNTIME_MISSING));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8057")
    @Test
    @DisplayName("a runtime is a file of its name on the PATH, the first folder first: a folder of that name is passed over, the python of a folder comes before the python3 of a later one, and the variables count however their names are written")
    void aRuntimeIsAFileAndTheNamesOfTheVariablesAreReadInAnyCase() throws Exception {
        Path first = Files.createDirectory(root.resolve("first"));
        Path second = Files.createDirectory(root.resolve("second"));
        for (String name : List.of("node", "node.exe")) {
            Files.createDirectory(first.resolve(name));
            Files.createFile(second.resolve(name));
        }
        String path = first + File.pathSeparator + second;

        List<List<String>> node = List.of(List.of("node", "-x"));
        assertThat(LanguageDiscovery.onThePath(node, Map.of("PATH", path)))
                .containsExactly(List.of(second.resolve("node").toString(), "-x"));
        assertThat(LanguageDiscovery.onThePath(node, Map.of("Path", path, "PathExt", ".COM;.EXE")))
                .containsExactly(List.of(second.resolve("node.exe").toString(), "-x"));

        Path environment = Files.createFile(first.resolve("python"));
        Path system = Files.createFile(second.resolve("python3"));
        assertThat(LanguageDiscovery.onThePath(List.of(List.of("python3"), List.of("python")), Map.of("PATH", path)))
                .containsExactly(List.of(environment.toString()), List.of(system.toString()));
    }

    /** The variables of a call whose {@code PATH} is this folder alone. */
    private static Map<String, String> onThePath(Path folder) {
        Map<String, String> variables = new HashMap<>(Calls.silent().variables());
        variables.replaceAll((name, value) -> "PATH".equalsIgnoreCase(name) ? folder.toString() : value);
        return variables;
    }

    /** What the scan says with a Python that gives {@code version} as its own. */
    private ErrorKey refusalOfPython(String version, Path source) {
        String print = "print(" + version + ")";
        LanguageDiscovery discovery = new LanguageDiscovery(Duration.ofMinutes(2),
                _ -> List.of(List.of("python3", "-c", print), List.of("python", "-c", print)));
        return catchThrowableOfType(FailureException.class,
                () -> discovery.discover(SourceScanLanguage.PYTHON, List.of(source), root, null, Calls.silent().variables())).code();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7666")
    @Test
    @DisplayName("what a discoverer refuses comes back whole: a source that cannot be parsed with its line, and every file without a kind")
    void aRefusalOfTheDiscovererComesBackWhole() throws Exception {
        LanguageDiscovery discovery = new LanguageDiscovery(Duration.ofMinutes(2), Tool::commands);
        Path bad = source("test_bad.py", "def test_x(:\n    pass\n");
        Path one = source("one.test.js", "test('one', () => {});\n");
        Path two = source("two.test.js", "test('two', () => {});\n");

        LanguageDiscovery.Discovery ofPy = discovery.discover(SourceScanLanguage.PYTHON, List.of(bad), root, null, Calls.silent().variables());
        LanguageDiscovery.Discovery ofJs = discovery.discover(SourceScanLanguage.JS, List.of(one, two), root, null, Calls.silent().variables());

        assertThat(ofPy.tests()).isEmpty();
        assertThat(ofPy.refusal()).contains("test_bad.py:1", "cannot parse");
        assertThat(ofJs.tests()).isEmpty();
        assertThat(ofJs.refusal()).contains("one.test.js", "two.test.js", "veridgerKind");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7667")
    @Test
    @DisplayName("a discoverer that outlives its time is ended and the scan of that language is refused")
    void aDiscovererThatOutlivesItsTimeIsEnded() throws Exception {
        Path js = source("slow.test.js", "test('a', () => {});\n");
        LanguageDiscovery hurried = new LanguageDiscovery(Duration.ofMillis(1), Tool::commands);

        assertThatThrownBy(() -> hurried.discover(SourceScanLanguage.JS, List.of(js), root, null, Calls.silent().variables()))
                .isInstanceOfSatisfying(FailureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(ClientErrorCode.TESTS_DISCOVERY_FAILED);
                    assertThat(refused.arguments().get(1)).contains("did not finish");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7668")
    @Test
    @DisplayName("the variables that load other code into node or python are not passed to them")
    void theVariablesThatChangeTheRuntimeAreRemoved() {
        assertThat(List.of("NODE_OPTIONS", "node_path", "PYTHONPATH", "PythonStartup", "PYTHONHOME"))
                .allMatch(LanguageDiscovery::changesTheRuntime);
        assertThat(List.of("PATH", "HOME", "SYSTEMROOT", "TEMP", "LANG")).noneMatch(LanguageDiscovery::changesTheRuntime);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7669")
    @Test
    @DisplayName("a file of the work folder that cannot be deleted stays behind alone: the others are deleted all the same, a link to a folder outside without what is in it")
    void deletesTheRestOfTheWorkFolder() throws Exception {
        Path work = Files.createDirectories(root.resolve("work"));
        for (String name : List.of("a.txt", "held.txt", "z.txt")) {
            Files.writeString(work.resolve(name), "x", StandardCharsets.UTF_8);
        }
        Files.writeString(Files.createDirectory(work.resolve("js")).resolve("tool.js"), "x", StandardCharsets.UTF_8);
        Path outside = Files.writeString(Files.createDirectory(root.resolve("outside")).resolve("kept.txt"), "x", StandardCharsets.UTF_8);
        DirectoryLinks.createDirectoryLink(work.resolve("js").resolve("link"), outside.getParent());
        FaultFileSystem held = new FaultFileSystem(FileSystems.getDefault())
                .failing(Operation.DELETE, path -> path.endsWith("held.txt"));

        LanguageDiscovery.deleteQuietly(held.wrap(work));

        assertThat(held.calls()).containsExactly("DELETE held.txt");
        try (Stream<Path> left = Files.walk(work)) {
            assertThat(left).containsExactlyInAnyOrder(work, work.resolve("held.txt"));
        }
        assertThat(outside).exists();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7670")
    @Test
    @DisplayName("a work folder that cannot be listed is left as it is, without a failure")
    void leavesAWorkFolderThatCannotBeListed() throws Exception {
        Path work = Files.createDirectories(root.resolve("work"));
        Path file = Files.writeString(work.resolve("a.txt"), "x", StandardCharsets.UTF_8);
        FaultFileSystem unlisted = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.LIST, _ -> true);

        LanguageDiscovery.deleteQuietly(unlisted.wrap(work));

        assertThat(unlisted.calls()).containsExactly("LIST work");
        assertThat(file).exists();
    }
}
