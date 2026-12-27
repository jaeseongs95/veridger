// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.domain.rule.TestCaseResult;

/**
 * One line of the Veridger test manifest v3, checked: the header, a test method with the numbers of the cases it checks, the
 * result of a case, or the code coverage of the run. A case is named by its number alone; the name of a test is shown and compared, never used to find a case.
 */
public sealed interface TestRecord {

    /** The line of the file the record came from (1 for the first line). */
    long line();

    /**
     * The first line: the tool that wrote the file, the suite whose tests the file holds, and the environment ({@code variant})
     * they ran in, when the run names one.
     */
    record Header(@Nullable String tool, @Nullable String toolVersion, String suite, @Nullable String variant, long line)
            implements TestRecord {
    }

    /**
     * A test method: its name, the kind that its class declares, and the numbers of the cases it checks, none for a test
     * without a number.
     */
    record TestLine(String name, String caseKind, List<String> caseIds, @Nullable String framework, @Nullable String path,
            boolean disabled, long line) implements TestRecord {

        public TestLine {
            caseIds = List.copyOf(caseIds);
        }
    }

    /** How much of the code the tests of the file ran. */
    record CoverageLine(CodeCoverage coverage, long line) implements TestRecord {
    }

    /** The result of the case {@code caseId}, with the parts that its test method gave. */
    record ResultLine(String caseId, TestCaseResult result, long line) implements TestRecord {
    }
}
