// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.StringWriter;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.testformat.TestRecord.CoverageLine;

@VeridgerKind("UNIT")
class CoverageReportsTest {

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    /** Line 3 ran in part, line 4 did not run, and line 5 has two branches, of which one ran. */
    private static final String JACOCO_UNIT = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "report.dtd">
            <report name="shop">
              <sessioninfo id="build" start="1" dump="2"/>
              <package name="org/shop">
                <class name="org/shop/Cart" sourcefilename="Cart.java">
                  <method name="add" desc="()V" line="3"><counter type="LINE" missed="1" covered="2"/></method>
                </class>
                <sourcefile name="Cart.java">
                  <line nr="3" mi="1" ci="2" mb="0" cb="0"/>
                  <line nr="4" mi="3" ci="0" mb="0" cb="0"/>
                  <line nr="5" mi="0" ci="4" mb="1" cb="1"/>
                  <counter type="LINE" missed="1" covered="2"/>
                </sourcefile>
              </package>
            </report>
            """;
    /** The same file in the integration tests, which ran line 4 and both branches of line 5. */
    private static final String JACOCO_INTEGRATION = """
            <report name="shop"><package name="org/shop"><sourcefile name="Cart.java">
              <line nr="3" mi="3" ci="0" mb="0" cb="0"/>
              <line nr="4" mi="0" ci="3" mb="0" cb="0"/>
              <line nr="5" mi="0" ci="4" mb="0" cb="2"/>
            </sourcefile></package></report>
            """;
    private static final String PYTHON = """
            <?xml version="1.0" ?>
            <coverage version="7.11.0" line-rate="0.5" branch-rate="0.5">
              <sources><source>/work/tools</source></sources>
              <packages><package name="."><classes>
                <class name="badge.py" filename="badge.py"><methods/><lines>
                  <line number="1" hits="1"/>
                  <line number="2" hits="1" branch="true" condition-coverage="50% (1/2)" missing-branches="4"/>
                  <line number="4" hits="0"/>
                </lines></class>
              </classes></package></packages>
            </coverage>
            """;
    /** Branch 0 ran in the first record and branch 1 in the second: together both ran. */
    private static final String LCOV = """
            TN:
            SF:src/index.js
            FN:1,main
            DA:1,5
            DA:2,0
            BRDA:1,0,0,2
            BRDA:1,0,1,-
            LF:2
            LH:1
            end_of_record
            TN:second
            SF:src/index.js
            DA:1,1
            BRDA:1,0,0,0
            BRDA:1,0,1,1
            end_of_record
            """;

    private static CodeCoverage read(String... reports) throws IOException {
        CoverageReports measured = new CoverageReports();
        for (String report : reports) {
            measured.add(ManifestText.utf8(report), UnaryOperator.identity());
        }
        return measured.total(COMMIT);
    }

    private static CodeCoverage coverage(long lines, long ran, long branches, long branchesRan) {
        return new CodeCoverage(COMMIT, new CodeCoverage.Part(lines, ran), new CodeCoverage.Part(branches, branchesRan));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8315")
    @Test
    @DisplayName("JaCoCo, coverage.py and lcov reports add up; a line that several reports measure counts once and ran when it ran in one of them, and equal names in two packages are two files")
    void reportsOfModulesAndLanguagesAddUp() throws IOException {
        assertThat(read(JACOCO_UNIT)).isEqualTo(coverage(3, 2, 2, 1));
        assertThat(read(JACOCO_UNIT, JACOCO_INTEGRATION)).isEqualTo(coverage(3, 3, 2, 2));
        assertThat(read(PYTHON)).isEqualTo(coverage(3, 2, 2, 1));
        assertThat(read(LCOV)).isEqualTo(coverage(2, 1, 2, 2));
        assertThat(read(JACOCO_UNIT, PYTHON, LCOV, JACOCO_INTEGRATION)).isEqualTo(coverage(8, 6, 6, 5));

        CoverageReports packages = new CoverageReports();
        packages.add(ManifestText.utf8(LCOV), name -> "one/" + name);
        packages.add(ManifestText.utf8(LCOV), name -> "two/" + name);
        assertThat(packages.files()).isEqualTo(2);
        assertThat(packages.total(COMMIT)).isEqualTo(coverage(4, 2, 4, 4));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-g4-1")
    @Test
    @DisplayName("a report that begins with a byte order mark is read by its own format: lcov as well as the XML of JaCoCo and coverage.py")
    void aByteOrderMarkDoesNotDecideTheFormat() throws IOException {
        String mark = "\uFEFF";

        assertThat(read(mark + LCOV)).isEqualTo(coverage(2, 1, 2, 2));
        assertThat(read(mark + JACOCO_UNIT)).isEqualTo(coverage(3, 2, 2, 1));
        assertThat(read(mark + PYTHON)).isEqualTo(coverage(3, 2, 2, 1));
    }

    static Stream<Arguments> brokenReports() {
        return Stream.of(
                Arguments.of("", IngestProblem.NOT_COVERAGE, 1L),
                Arguments.of("{\"total\": 1}\n", IngestProblem.NOT_COVERAGE, 1L),
                Arguments.of("<testsuite/>", IngestProblem.NOT_COVERAGE, 1L),
                Arguments.of("<report name=\"empty\"/>", IngestProblem.NO_LINES, 0L),
                Arguments.of("<report>\n<package name=\"p\">\n<sourcefile name=\"A.java\">\n<line nr=\"x\" ci=\"1\"/></sourcefile></package></report>",
                        IngestProblem.BAD_COVERAGE, 4L),
                Arguments.of("<report>\n<line nr=\"1\" ci=\"1\" cb=\"0\" mb=\"0\"/></report>", IngestProblem.BAD_COVERAGE, 2L),
                Arguments.of("<coverage>\n<class filename=\"a.py\">\n<line number=\"1\" hits=\"1\" branch=\"true\" condition-coverage=\"150% (3/2)\"/></class></coverage>",
                        IngestProblem.BAD_COVERAGE, 3L),
                Arguments.of("<report>\n<package name=\"p\">", IngestProblem.MALFORMED_XML, 2L),
                Arguments.of("<!DOCTYPE report [<!ENTITY x SYSTEM \"file:///no/such/file\">]>\n<report>\n<package name=\"p\">&x;</package></report>",
                        IngestProblem.MALFORMED_XML, 3L),
                Arguments.of("<report>\n" + "<group name=\"g\">".repeat(IngestLimits.MAX_XML_DEPTH), IngestProblem.TOO_DEEP, 2L),
                Arguments.of("TN:\nSF:a.js\nDA:1\nend_of_record\n", IngestProblem.BAD_COVERAGE, 3L),
                Arguments.of("DA:1,1\n", IngestProblem.BAD_COVERAGE, 1L),
                Arguments.of("SF:a.js\nDA:0,1\nend_of_record\n", IngestProblem.BAD_COVERAGE, 2L),
                Arguments.of("SF:a.js\nDA:1,1\n", IngestProblem.BAD_COVERAGE, 2L));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8316")
    @ParameterizedTest
    @MethodSource("brokenReports")
    @DisplayName("a report that is of no known format, breaks its format, was cut off, nests too deep or refers to an entity of its document type is refused with the problem and the line")
    void aBrokenReportIsRefusedWithItsLine(String report, IngestProblem problem, long line) {
        assertThatThrownBy(() -> read(report)).isInstanceOfSatisfying(IngestFormatException.class, refused -> {
            assertThat(refused.problem()).isEqualTo(problem);
            assertThat(refused.line()).isEqualTo(line);
        });
    }

    private static String line(String commit, String numbers) {
        return "{\"format_version\":3,\"kind\":\"coverage\",\"commit\":\"" + commit + "\"," + numbers + "}\n";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8317")
    @Test
    @DisplayName("the coverage line of a file is read as it was written; a second one, a commit that is not whole, more covered than there are and a coverage of no line are refused")
    void theCoverageLineOfAFile() throws IOException {
        CodeCoverage coverage = coverage(10, 8, 4, 1);
        StringWriter written = new StringWriter();
        TestNdjsonWriter writer = new TestNdjsonWriter(written);
        writer.write(new TestRecord.Header(null, null, "backend", null, 1));
        writer.write(new CoverageLine(coverage, 2));

        assertThat(ManifestText.read(written.toString()).get(1)).isEqualTo(new CoverageLine(coverage, 2));

        String numbers = "\"lines_total\":10,\"lines_covered\":8,\"branches_total\":4,\"branches_covered\":1";
        String good = line(COMMIT, numbers);
        assertRefused(good + good, IngestProblem.COVERAGE_TWICE, 3);
        assertRefused(line("0123456", numbers), IngestProblem.BAD_FIELD, 2);
        assertRefused(line(COMMIT, numbers.replace("\"lines_covered\":8", "\"lines_covered\":11")), IngestProblem.BAD_FIELD, 2);
        assertRefused(line(COMMIT, numbers.replace("\"branches_covered\":1", "\"branches_covered\":-1")), IngestProblem.BAD_FIELD, 2);
        assertRefused(line(COMMIT, numbers.replace("\"lines_total\":10,\"lines_covered\":8", "\"lines_total\":0,\"lines_covered\":0")),
                IngestProblem.BAD_FIELD, 2);
    }

    private static void assertRefused(String lines, IngestProblem problem, long line) {
        assertThatThrownBy(() -> ManifestText.read(ManifestText.HEADER + lines))
                .isInstanceOfSatisfying(IngestFormatException.class, refused -> {
                    assertThat(refused.problem()).isEqualTo(problem);
                    assertThat(refused.line()).isEqualTo(line);
                });
    }
}
