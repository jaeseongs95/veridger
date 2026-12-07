// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The rows of docs/testing/TEST_CASES.md and the ids of the tests hold together (I-0130, section 1.7 of the catalogue):
 * I0130-01 .. I0130-04 run the check on the repository, I0130-05 .. I0130-18 run it on small catalogues and sources that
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

                    @DisplayName("Q-01: in no table at all")
                    void nowhere() {
                    }
                }
                """;

        TestCaseRows.Result result = check(directory, catalogue, source);

        assertThat(result.rowsWithoutTest()).isEmpty();
        assertThat(result.duplicateRows()).isEmpty();
        assertThat(result.supersededWithoutRow()).isEmpty();
        assertThat(result.testIdsWithoutRow()).containsExactly("Q-01 (Sample0.java)");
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

    @Test
    @DisplayName("I0130-13: an id that ends in capital letters and a number, or in a hyphen and capital letters, is a row, and the end of it is not cut off")
    void aWiderIdIsARow(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | MCR-H07 | MCP | given | when | then |
                | R5-F2 | UNIT | given | when | then |
                | R9-D0054 | UNIT | given | when | then |
                | AB-0006-RACE | UNIT | given | when | then |
                | R9-D0095-C | UNIT | given | when | then |
                | R9-D0095-D | UNIT | given | when | then |
                | MCR-ST01 | MCP | given | when | then |
                | R9-D0095 | UNIT | given | when | then |
                | R8-B2 | UNIT | **removed by 4.0.0 (grantWithKey):** given | when | then |
                """;
        String source = """
                class Sample {
                    @DisplayName("MCR-H07: ordered by id")
                    void order() {
                    }

                    @DisplayName("R5-F2 and R9-D0054: two rows in one label")
                    void two() {
                    }

                    @DisplayName("AB-0006-RACE: two registrations")
                    void race() {
                    }

                    @DisplayName("R9-D0095-C: the suffix is part of the id")
                    void suffix() {
                    }

                    @DisplayName("R9-D0095-Dx: the suffix of an id is not a word that goes on")
                    void word() {
                    }
                }
                """;

        TestCaseRows.Result result = check(directory, catalogue, source);

        assertThat(result.rowsWithoutTest()).containsExactly("R9-D0095-D (line 8)", "MCR-ST01 (line 9)");
        assertThat(result.testIdsWithoutRow()).isEmpty();
    }

    @Test
    @DisplayName("I0130-14: an id of the wider form in prose, in a table that is no case table or in a text that is no id is no row")
    void aWiderIdOutsideACaseTableIsNoRow(@TempDir Path directory) throws IOException {
        String catalogue = """
                Prose names R5-F2 and MCR-H07 and AB-0006-RACE.

                | ID | Notes |
                |---|---|
                | R5-F2 | a table that is no case table |

                # Another table

                | Name | Level |
                |---|---|
                | MCR-H07 | not a table of ids |

                # The cases

                | ID | Level | Given | When | Then |
                |---|---|---|---|---|
                | R5-F3 | UNIT | given | when | then |
                | not an id | UNIT | **removed by X:** given | when | then |
                | SHA-256 and more | UNIT | given | when | then |
                | R5-F3 is not R5-F4 | UNIT | given | when | then |
                """;
        String source = """
                class Sample {
                    @DisplayName("R5-F2: known by the table of notes")
                    void notes() {
                    }

                    @DisplayName("MCR-H07: only in a table with another header")
                    void other() {
                    }
                }
                """;

        TestCaseRows.Result result = check(directory, catalogue, source);

        assertThat(result.rowsWithoutTest()).containsExactly("R5-F3 (line 17)");
        assertThat(result.testIdsWithoutRow()).containsExactly("MCR-H07 (Sample0.java)");
        assertThat(result.duplicateRows()).isEmpty();
    }

    @Test
    @DisplayName("I0130-15: the ids in the first cell of a table of old ids (a list, a range, a note) are known to a test label but are no rows")
    void theIdsOfAnOldTableAreKnown(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | A-01 | UNIT | given | when | then |

                | Old | Check | New | Disposition |
                |---|---|---|---|
                | E-04, E-05 | two checks | A-01 | kept |
                | E-07 .. E-09 | three checks | A-01 | kept |
                | V1 (description) | text | A-01 | rewritten |

                # A heading ends the table, so the ids below it are not known

                | Other | Check |
                |---|---|
                | E-20 | not an old table |
                """;
        String source = """
                class Sample {
                    @DisplayName("A-01: carried")
                    void one() {
                    }

                    @DisplayName("E-04: in a list")
                    void four() {
                    }

                    @DisplayName("E-05 and E-08: a list and a range")
                    void five() {
                    }

                    @DisplayName("E-10: not listed")
                    void ten() {
                    }

                    @DisplayName("E-20: below another table")
                    void twenty() {
                    }
                }
                """;

        TestCaseRows.Result result = check(directory, catalogue, source);

        assertThat(result.testIdsWithoutRow()).containsExactly("E-10 (Sample0.java)", "E-20 (Sample0.java)");
        assertThat(result.rowsWithoutTest()).isEmpty();
    }

    @Test
    @DisplayName("I0130-16: a note in parentheses after the id of a row is allowed, a text that follows without a space is no note")
    void aNoteInParenthesesFollowsTheRowId(@TempDir Path directory) throws IOException {
        String catalogue = HEADER + """
                | A-01 (SCH-038) | UNIT | given | when | then |
                | A-02(x) | UNIT | given | when | then |
                | A-03 (open | UNIT | given | when | then |
                """;
        String source = """
                class Sample {
                    @DisplayName("A-01: carried")
                    void one() {
                    }
                }
                """;

        assertThat(check(directory, catalogue, source).rowsWithoutTest()).isEmpty();
        assertThat(check(directory, catalogue).rowsWithoutTest()).containsExactly("A-01 (line 3)");
    }

    @Test
    @DisplayName("I0130-17: a range with no blank or after a digit or capitals and a list with several blanks are read, also with long runs of blanks or capitals in the label")
    void rangesAndListsAreReadWhateverTheBlanks() {
        String blanks = " ".repeat(100_000);
        String capitals = "Q".repeat(100_000);

        assertThat(TestCaseRows.allIds("a range without blanks A-01to03")).contains("A-01", "A-02", "A-03");
        assertThat(TestCaseRows.allIds("9AB-04 .. AB-06 a range after a digit")).contains("AB-04", "AB-05", "AB-06");
        assertThat(TestCaseRows.allIds("XYZ-07 .. XYZ-09 a range after capitals")).contains("XYZ-07", "XYZ-08", "XYZ-09");
        assertThat(TestCaseRows.allIds("AB-04 to 06 and AB-10 .. AB-11")).contains("AB-05", "AB-10", "AB-11");
        assertThat(TestCaseRows.allIds("a text with no range A-01 and B-02 or C-03 and no more"))
                .containsExactlyInAnyOrder("A-01", "B-02", "C-03");
        assertThat(TestCaseRows.leadingIds("D-01   &   D-02  and  D-09: a list with several blanks"))
                .containsExactly("D-01", "D-02", "D-09");
        assertThat(TestCaseRows.leadingIds("  D-01 .. D-03 and D-05")).contains("D-01", "D-02", "D-03", "D-05");
        assertThat(TestCaseRows.leadingIds("D-01, no list")).containsExactly("D-01");

        // the runs are read in one pass: blanks inside a range, on both sides of its dots, capitals before an id and blanks
        // after it
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            assertThat(TestCaseRows.allIds("C-01" + blanks + ".. C-03: a range over a long run of blanks")).contains("C-02");
            assertThat(TestCaseRows.allIds("E-01" + blanks + ".." + blanks + "E-03: blanks on both sides")).contains("E-02");
            assertThat(TestCaseRows.allIds("a run of capitals " + capitals + "-01" + blanks + "x that is no range")).hasSize(1);
            assertThat(TestCaseRows.allIds("a run of blanks " + blanks + " and nothing else")).isEmpty();
            assertThat(TestCaseRows.leadingIds("F-01" + blanks + ".." + blanks + "F-03: a list"))
                    .contains("F-01", "F-02", "F-03");
            assertThat(TestCaseRows.leadingIds("F-01" + blanks + "and" + blanks + "F-09: a list"))
                    .containsExactly("F-01", "F-09");
        });
    }

    @Test
    @DisplayName("I0130-18: a Java file below src/<name with test in it>/ is a test source, a file of another source set, a file that is no Java file and a directory of a skipped name are not")
    void theTestSourcesAreFoundByTheirPath(@TempDir Path directory) throws IOException {
        List<String> tests = List.of("ledger-x/src/test/java/A.java", "ledger-x/src/serverTest/java/p/B.java",
                "ledger-x/src/testFixtures/java/C.java", "ledger-x/src/IntegrationTest/java/D.JAVA", "src/mytests/E.java",
                "src/test/.java", "a/src/b/src/test/java/F.java", "src/src/test/G.java");
        List<String> others = List.of("ledger-x/src/main/java/H.java", "ledger-x/src/test/resources/I.txt",
                "test/src/main/java/J.java", "src/Test.java", "src/test/java/K.java.txt", "src/main/test/L.java",
                "ssrc/test/M.java", "tests/src/N.java", "build/src/test/java/O.java", "ledger-x/build/src/test/java/P.java",
                "node_modules/src/test/Q.java", ".git/src/test/R.java");
        for (String path : List.of(tests, others).stream().flatMap(List::stream).toList()) {
            Path file = directory.resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "class X {}\n");
        }
        List<String> found = TestCaseRows.testSources(directory).stream()
                .map(file -> directory.relativize(file).toString().replace('\\', '/')).toList();

        assertThat(found).containsExactlyInAnyOrderElementsOf(tests);
        // the same question on bare paths: the directory is right below src, its name has test in it, the path ends in .java
        assertThat(TestCaseRows.isTestSource("/src/test/java/A.java")).isTrue();
        assertThat(TestCaseRows.isTestSource("/SRC/TEST/A.JAVA")).isTrue();
        assertThat(TestCaseRows.isTestSource("/x/src/y/src/test/z/A.java")).isTrue();
        assertThat(TestCaseRows.isTestSource("/src/test/" + "d/".repeat(50_000) + "A.java")).isTrue();
        assertThat(TestCaseRows.isTestSource("/src/test")).isFalse();
        assertThat(TestCaseRows.isTestSource("/src/test/")).isFalse();
        assertThat(TestCaseRows.isTestSource("/src//A.java")).isFalse();
        assertThat(TestCaseRows.isTestSource("/src/tes/A.java")).isFalse();
        assertThat(TestCaseRows.isTestSource("/src/test/A.java ")).isFalse();
        assertThat(TestCaseRows.isTestSource("/src/test/" + "d/".repeat(50_000) + "A.txt")).isFalse();
        assertThat(TestCaseRows.isTestSource("")).isFalse();
    }
}
