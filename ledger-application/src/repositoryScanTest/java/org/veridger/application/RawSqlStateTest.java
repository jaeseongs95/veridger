// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * TXA-06 (principle 7.1, the real path): a service test makes its state through the services. The cases that cannot
 * (a state that no service makes) keep their SQL, and each statement says why in the comment above it. The test reads the
 * sources of those cases.
 */
@VeridgerKind("UNIT")
class RawSqlStateTest {

    private static final Path TESTS = Path.of("src", "integrationTest", "java", "org", "veridger", "application");
    private static final Pattern RAW_WRITE = Pattern.compile("\\.jdbc\\(\\)\\.sql\\(\"\\s*(UPDATE|INSERT|DELETE)\\b");
    private static final String WHY = "// SQL, not a service: ";

    /** The cases of the row that keep their SQL: SVC-TRN-05, MCR-H10, MCR-L02, MCR-L04 and MCR-ST01 (imported rows). */
    private static final List<String> FILES_WITH_RAW_STATE = List.of("TransitionTest.java", "ReadQueryTest.java");

    private static List<String> lines(String file) throws IOException {
        return Files.readAllLines(TESTS.resolve(file));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0792")
    @Test
    @DisplayName("TXA-06: every statement that writes state with SQL in the cases that no service can make (SVC-TRN-05, MCR-H10, MCR-L02, MCR-L04, MCR-ST01) has a comment above it that says why no service can make the state")
    void txa06_rawSqlStatementsSayWhy() throws IOException {
        List<String> unexplained = new ArrayList<>();
        int statements = 0;
        for (String file : FILES_WITH_RAW_STATE) {
            List<String> lines = lines(file);
            for (int i = 0; i < lines.size(); i++) {
                if (!RAW_WRITE.matcher(lines.get(i)).find()) {
                    continue;
                }
                statements++;
                String above = i == 0 ? "" : lines.get(i - 1).strip();
                if (!above.startsWith(WHY) || above.length() == WHY.length()) {
                    unexplained.add(file + ":" + (i + 1));
                }
            }
        }
        assertThat(statements).as("the cases do keep their SQL").isGreaterThanOrEqualTo(7);
        assertThat(unexplained).as("statements without the comment that says why").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0791")
    @Test
    @DisplayName("TXA-06: SVC-SAV-04 makes its state through CommonCodeService.set and SaveService.save (a category that is active when the issue is saved and retired afterwards), with no SQL")
    void txa06_retiredCategoryCaseUsesTheServices() throws IOException {
        String source = String.join("\n", lines("SaveTest.java"));
        int start = source.indexOf("void sav04_retiredCategoryStaysOnUnrelatedEdits");
        assertThat(start).as("the case exists").isPositive();
        int end = source.indexOf("@Test", start);
        String body = source.substring(start, end < 0 ? source.length() : end);

        assertThat(body).contains("codes.set(new CodeCommand(", "SaveService.class).save(");
        assertThat(body).contains("\"ACTIVE\"").contains("\"INACTIVE\"");
        assertThat(body.indexOf("\"ACTIVE\"")).isLessThan(body.indexOf("SaveService.class).save("));
        assertThat(body.indexOf("SaveService.class).save(")).isLessThan(body.indexOf("\"INACTIVE\""));
        assertThat(body).doesNotContain("jdbc()").doesNotContain(".sql(");
    }
}
