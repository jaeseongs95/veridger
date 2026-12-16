// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PythonScannerBoundaryUnitTest {

    @Test
    @DisplayName("PythonSourceTestScanner cleanPythonDoc matches inspect.cleandoc including tabs, empty/null, and leading blanks")
    void cleanPythonDocBoundaries() {
        assertThat(PythonSourceTestScanner.cleanPythonDoc(null)).isEmpty();
        assertThat(PythonSourceTestScanner.cleanPythonDoc("")).isEmpty();
        assertThat(PythonSourceTestScanner.cleanPythonDoc("   \n\t\n  ")).isEmpty();
        assertThat(PythonSourceTestScanner.cleanPythonDoc("Summary only\n   \n")).isEqualTo("Summary only");
        assertThat(PythonSourceTestScanner.cleanPythonDoc("\n\tFirst line\n\t\tIndented\r\n\tLast\n"))
                .isEqualTo("First line\n        Indented\nLast");
        assertThat(PythonSourceTestScanner.cleanPythonDoc("Head\n\ta\tb\n\tc"))
                .isEqualTo("Head\na       b\nc");
    }

    @Test
    @DisplayName("PythonSourceTestScanner handles raw/unicode docstring prefixes, non-prefix expressions, and EOF strings")
    void scannerPrefixAndEofStringBoundaries() {
        String source = """
                def test_raw_doc():
                    r'''Raw docstring purpose.'''
                    x = 'unterminated at eof

                def test_non_prefix():
                    foo'''not a docstring'''
                    bar = "ok"

                def test_bad_prefix():
                    z'''also not a docstring'''
                    return 1
                """;
        List<ScannedTestCase> cases = PythonSourceTestScanner.scan(source, "tests/test_edges.py");
        assertThat(cases).extracting(ScannedTestCase::rawTestRef)
                .contains("tests.test_edges.test_raw_doc", "tests.test_edges.test_non_prefix",
                        "tests.test_edges.test_bad_prefix");
        ScannedTestCase raw = cases.stream().filter(c -> c.rawTestRef().endsWith("test_raw_doc")).findFirst().orElseThrow();
        assertThat(raw.purpose()).isEqualTo("Raw docstring purpose.");
        ScannedTestCase nonPrefix = cases.stream().filter(c -> c.rawTestRef().endsWith("test_non_prefix")).findFirst()
                .orElseThrow();
        assertThat(nonPrefix.purpose()).isNull();
    }
}
