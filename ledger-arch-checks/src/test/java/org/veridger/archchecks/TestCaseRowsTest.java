// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The rows of docs/testing/TEST_CASES.md and the ids of the tests hold together (I-0130, section 1.7 of the catalogue):
 * I0130-01 .. I0130-04 run the check on the repository, I0130-05 .. I0130-12 run it on small catalogues and sources that
 * are written into a temporary directory, so that the rule is shown to catch what it says.
 */
class TestCaseRowsTest {

    private static final String HEADER = """
            | ID | Level | Given | When | Then |
            |---|---|---|---|---|
            """;

    private static final class RepositoryRun {
        private static final TestCaseRows.Result RESULT = run();

        private static TestCaseRows.Result run() {
            Path root = BuildScriptRulesTest.repoRoot();
            return TestCaseRows.check(root.resolve("docs/testing/TEST_CASES.md"), TestCaseRows.testSources(root));
        }
    }

    private static Path write(Path directory, String name, String text) throws IOException {
        return Files.writeString(directory.resolve(name), text);
    }

    private static TestCaseRows.Result check(Path directory, String catalogue, String... sources) throws IOException {
        Path document = write(directory, "TEST_CASES.md", catalogue);
        List<Path> files = new ArrayList<>();
        for (int index = 0; index < sources.length; index++) {
            files.add(write(directory, "Sample" + index + ".java", sources[index]));
        }
        return TestCaseRows.check(document, files);
    }

    @Test
    @DisplayName("I0130-01: every case row of TEST_CASES.md has a test that carries its id or one status mark")
    void everyRowHasATestOrAMark() {
        assertThat(RepositoryRun.RESULT.rowsWithoutTest()).as("rows without a test id and without a status mark").isEmpty();
    }

    @Test
    @DisplayName("I0130-02: every id at the start of a test label has a row in TEST_CASES.md")
    void everyTestIdHasARow() {
        assertThat(RepositoryRun.RESULT.testIdsWithoutRow()).as("test label ids without a row").isEmpty();
    }

    @Test
    @DisplayName("I0130-03: no id is the first cell of two rows")
    void noRowIdIsRepeated() {
        assertThat(RepositoryRun.RESULT.duplicateRows()).as("ids of two rows").isEmpty();
    }

    @Test
    @DisplayName("I0130-04: every id that a superseded mark names has a row")
    void supersededMarksNameRows() {
        assertThat(RepositoryRun.RESULT.supersededWithoutRow()).as("superseded marks that name an id without a row").isEmpty();
    }

    @Test
    @DisplayName("I0130-05: a row without a test is named by its id and line, a row with a test is not")
    void aRowWithoutATestIsNamed(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | A-01 | UNIT | given | when | then |
                | A-02 | UNIT | given | when | then |
                """;
        String source = """
                class Sample {
                    @Test
                    @DisplayName("A-01: it works")
                    void works() {
                    }
                }
                """;

        TestCaseRows.Result result = check(directory, catalogue, source);

        assertThat(result.rowsWithoutTest()).containsExactly("A-02 (line 4)");
        assertThat(result.testIdsWithoutRow()).isEmpty();
        assertThat(result.duplicateRows()).isEmpty();
        assertThat(result.supersededWithoutRow()).isEmpty();
    }

    @Test
    @DisplayName("I0130-06: removed, superseded and not JUnit marks at the start of the third cell count, other bold text does not")
    void onlyTheThreeMarksAtTheStartCount(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | A-01 | UNIT | **removed by 4.0.0 (SessionKeyService):** old text | when | then |
                | A-02 | UNIT | **superseded by A-01:** old text | when | then |
                | A-03 | UNIT | **not JUnit (Gradle task verifyRuntimeClasspath):** old text | when | then |
                | A-04 | UNIT | **removed** old text | when | then |
                | A-05 | UNIT | **not JUnit** old text | when | then |
                | A-06 | UNIT | old text **removed by Y:** | when | then |
                | A-07 | UNIT | given | **removed by Y:** when | then |
                """;

        TestCaseRows.Result result = check(directory, catalogue);

        assertThat(result.rowsWithoutTest()).containsExactly("A-04 (line 6)", "A-05 (line 7)", "A-06 (line 8)",
                "A-07 (line 9)");
        assertThat(result.supersededWithoutRow()).isEmpty();
    }

    @Test
    @DisplayName("I0130-07: a test id without a row is named, an id in a comment or in a plain string carries nothing")
    void testIdsWithoutARowAreNamed(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | A-01 | UNIT | given | when | then |
                | A-77 | UNIT | given | when | then |
                | A-88 | UNIT | given | when | then |
                """;
        String source = """
                class Sample {
                    @DisplayName("A-01: has a row")
                    void one() {
                    }

                    @DisplayName("A-09: has no row")
                    void nine() {
                    }

                    @DisplayName("X-01..03 a range of which no end has a row")
                    void range() {
                    }

                    // @DisplayName("A-77: only in a comment")
                    /* @DisplayName("A-77: only in a block comment") */
                    private static final String TEXT = "@DisplayName(\\"A-88: only in a string\\")";
                }
                """;

        TestCaseRows.Result result = check(directory, catalogue, source);

        assertThat(result.testIdsWithoutRow()).containsExactly("A-09 (Sample0.java)", "X-01 (Sample0.java)",
                "X-02 (Sample0.java)", "X-03 (Sample0.java)");
        assertThat(result.rowsWithoutTest()).containsExactly("A-77 (line 4)", "A-88 (line 5)");
    }

    @Test
    @DisplayName("I0130-08: an id that is the first cell of two rows is named")
    void aRepeatedRowIdIsNamed(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | A-01 | UNIT | **removed by X:** given | when | then |
                | A-02 | UNIT | **removed by X:** given | when | then |
                | A-01 | UNIT | **removed by X:** given | when | then |
                """;

        TestCaseRows.Result result = check(directory, catalogue);

        assertThat(result.duplicateRows()).containsExactly("A-01");
        assertThat(result.rowsWithoutTest()).isEmpty();
    }

    @Test
    @DisplayName("I0130-09: a superseded mark names a row that exists, or the pair is named")
    void aSupersededMarkNeedsItsTargets(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | A-01 | UNIT | **superseded by A-02, A-99 (and a note):** given | when | then |
                | A-02 | UNIT | given | when | then |
                """;
        String source = """
                class Sample {
                    @DisplayName("A-02: carried")
                    void two() {
                    }
                }
                """;

        TestCaseRows.Result result = check(directory, catalogue, source);

        assertThat(result.supersededWithoutRow()).containsExactly("A-01 -> A-99");
        assertThat(result.rowsWithoutTest()).isEmpty();
    }

    @Test
    @DisplayName("I0130-10: ranges, slash lists, rule labels, parameterized names, qualified annotations, several lines and range rows carry ids")
    void everyWayToCarryAnId(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | A-01 | UNIT | given | when | then |
                | A-02 | UNIT | given | when | then |
                | A-03 | UNIT | given | when | then |
                | A-04 | UNIT | given | when | then |
                | A-05 | UNIT | given | when | then |
                | A-06 | UNIT | given | when | then |
                | A-07 | UNIT | given | when | then |
                | A-08 | UNIT | given | when | then |
                | A-09 | UNIT | given | when | then |
                | A-10 | UNIT | given | when | then |
                | A-11 | UNIT | given | when | then |
                | A-12 | UNIT | given | when | then |
                | A-013 | UNIT | given | when | then |
                | B-01 .. B-03 | UNIT | given | when | then |
                | B-01 | UNIT | given | when | then |
                | B-02 | UNIT | given | when | then |
                | B-03 | UNIT | given | when | then |
                """;
        String source = """
                class Sample {
                    @DisplayName("A-01 .. A-03 three rows by a range")
                    void range() {
                    }

                    @DisplayName("A-04..05 two rows by a short range")
                    void shortRange() {
                    }

                    @DisplayName("A-06/07 two rows by a slash list")
                    void slashList() {
                    }

                    static final Object RULE = new Rule("A-08 a rule label", Sample::check);

                    @ParameterizedTest(name = "A-09: {0}")
                    void parameterized(String value) {
                    }

                    @org.junit.jupiter.api.DisplayName("A-10: the qualified annotation")
                    void qualified() {
                    }

                    @DisplayName("A-11: a text over"
                            + " several lines")
                    void lines() {
                    }

                    @DisplayName("a long text that carries A-12 in the middle")
                    void middle() {
                    }

                    @DisplayName("a013_the lower-case prefix")
                    void prefix() {
                    }
                }
                """;

        TestCaseRows.Result result = check(directory, catalogue, source);

        assertThat(result.isClean()).as("%s", result).isTrue();
    }

    @Test
    @DisplayName("I0130-11: lines of a table whose header is not ID and Level or Type are no case rows")
    void otherTablesAreNoCaseRows(@TempDir Path directory) throws IOException {
        String catalogue = """
                | ID | Status now | Run by the module tests |
                |---|---|---|
                | A-01 | first | text |
                | A-01 | second | text |

                | Old | Check | New | Disposition |
                |---|---|---|---|
                | E-01 | check | A-02 | kept |

                | ID | Type | Subject | Steps | Expected |
                |---|---|---|---|---|
                | M-01 | CHECK | **not JUnit (manual):** subject | steps | expected |
                """;
        String source = """
                class Sample {
                    @DisplayName("A-01: listed in the table of status rows")
                    void listed() {
                    }

                    @DisplayName("E-01: only in a table of old ids")
                    void old() {
                    }
                }
                """;

        TestCaseRows.Result result = check(directory, catalogue, source);

        assertThat(result.rowsWithoutTest()).isEmpty();
        assertThat(result.duplicateRows()).isEmpty();
        assertThat(result.supersededWithoutRow()).isEmpty();
        assertThat(result.testIdsWithoutRow()).containsExactly("E-01 (Sample0.java)");
    }

    @Test
    @DisplayName("I0130-12: a note in brackets after the id of a row is allowed, and the row is the id")
    void aNoteInBracketsFollowsTheRowId(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | A-01 [run on PostgreSQL, see 1.4a] | UNIT | given | when | then |
                """;
        String source = """
                class Sample {
                    @DisplayName("A-01: carried")
                    void one() {
                    }
                }
                """;

        assertThat(check(directory, catalogue).rowsWithoutTest()).containsExactly("A-01 (line 3)");
        assertThat(check(directory, catalogue, source).isClean()).isTrue();
    }
}
