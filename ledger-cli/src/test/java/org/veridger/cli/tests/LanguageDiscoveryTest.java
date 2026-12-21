// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.tests.LanguageDiscovery.Tool;
import org.veridger.cli.tests.ScannedTestCase.SourceScanLanguage;

class LanguageDiscoveryTest {

    @TempDir
    Path root;

    private Path source(String name, String text) throws Exception {
        Files.writeString(root.resolve("veridger-test-kinds.txt"), "** = UNIT\n", StandardCharsets.UTF_8);
        Path file = root.resolve(name);
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    @DisplayName("the JS and Python sources are read by the discoverers of their languages, which this program carries")
    void theDiscoverersOfTheLanguagesFindTheCases() throws Exception {
        LanguageDiscovery discovery = new LanguageDiscovery(Duration.ofMinutes(2));
        Path js = source("cart.test.js", "describe('Cart', () => { it.each([1, 2])('handles %i', () => {}); });\n");
        Path py = source("test_cart.py", "import pytest\n\n@pytest.mark.parametrize('n', [1, 2])\ndef test_rows(n):\n    pass\n");

        List<CaseLine> jsCases = discovery.discover(SourceScanLanguage.JS, List.of(js), root, null);
        List<CaseLine> pyCases = discovery.discover(SourceScanLanguage.PYTHON, List.of(py), root, null);

        assertThat(jsCases).extracting(c -> c.testRef().value()).containsExactly("Cart handles %i");
        assertThat(jsCases.getFirst().framework()).isEqualTo("jest");
        assertThat(jsCases.getFirst().path()).isEqualTo("cart.test.js");
        assertThat(pyCases).extracting(c -> c.testRef().value()).containsExactly("test_cart.test_rows");
        assertThat(pyCases.getFirst().framework()).isEqualTo("pytest");
        assertThat(pyCases.getFirst().caseKind()).isEqualTo("UNIT");
    }

    @Test
    @DisplayName("a missing runtime refuses that language with the commands tried; a refusal of the discoverer names the file")
    void aMissingRuntimeOrARefusedSourceStopsThatLanguage() throws Exception {
        Path py = source("test_bad.py", "def test_x(:\n    pass\n");
        LanguageDiscovery noPython = new LanguageDiscovery(Duration.ofMinutes(2),
                Map.of(Tool.PYTHON, List.of(List.of("veridger-no-such-python"))));

        assertThatThrownBy(() -> noPython.discover(SourceScanLanguage.PYTHON, List.of(py), root, null))
                .isInstanceOfSatisfying(FailureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(ErrorCode.TESTS_RUNTIME_MISSING);
                    assertThat(refused.arguments()).containsExactly("python", "veridger-no-such-python");
                });

        assertThatThrownBy(() -> new LanguageDiscovery(Duration.ofMinutes(2))
                .discover(SourceScanLanguage.PYTHON, List.of(py), root, null))
                .isInstanceOfSatisfying(FailureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(ErrorCode.TESTS_DISCOVERY_FAILED);
                    assertThat(refused.arguments().get(1)).contains("test_bad.py:1").contains("cannot parse");
                });
    }

    @Test
    @DisplayName("a discoverer that outlives its time is ended and the scan of that language is refused")
    void aDiscovererThatOutlivesItsTimeIsEnded() throws Exception {
        Path js = source("slow.test.js", "test('a', () => {});\n");
        LanguageDiscovery hurried = new LanguageDiscovery(Duration.ofMillis(1));

        assertThatThrownBy(() -> hurried.discover(SourceScanLanguage.JS, List.of(js), root, null))
                .isInstanceOfSatisfying(FailureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(ErrorCode.TESTS_DISCOVERY_FAILED);
                    assertThat(refused.arguments().get(1)).contains("did not finish");
                });
    }

    @Test
    @DisplayName("the variables that load other code into node or python are not passed to them")
    void theVariablesThatChangeTheRuntimeAreRemoved() {
        assertThat(List.of("NODE_OPTIONS", "node_path", "PYTHONPATH", "PythonStartup", "PYTHONHOME"))
                .allMatch(LanguageDiscovery::changesTheRuntime);
        assertThat(List.of("PATH", "HOME", "SYSTEMROOT", "TEMP", "LANG")).noneMatch(LanguageDiscovery::changesTheRuntime);
    }
}
