// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;

/** ARC-1X-04, OPK-017: the text rules of the test platform find what they are made for and never pass because a root is missing. */
class NoOneXRulesTest {

    @TempDir
    Path directory;

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.NoOneXRulesTest.aMissingRootIsAProblem()")
    @DisplayName("ARC-1X-04 / M1X-005 a root that does not exist is a problem, not a silent pass (a rule that cannot find the sources "
            + "checks nothing)")
    void aMissingRootIsAProblem() {
        assertThat(NoOneXRules.oneXText(directory.resolve("no-such-folder"))).singleElement().asString().contains("no-such-folder");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.NoOneXRulesTest.textThatNamesOneXIsFound()")
    @DisplayName("ARC-1X-04 / M1X-005 a Java or SQL file that names 1.x is found with its file and line; other file types and clean "
            + "files are not")
    void textThatNamesOneXIsFound() throws IOException {
        Files.writeString(directory.resolve("A.java"), "class A {\n    // as 1.x did\n}\n");
        Files.writeString(directory.resolve("b.sql"), "-- the legacy table\n");
        Files.writeString(directory.resolve("c.txt"), "legacy\n");
        Files.writeString(directory.resolve("D.java"), "class D {\n    // a TransitionException\n}\n");

        assertThat(NoOneXRules.oneXText(directory)).hasSize(2).anyMatch(problem -> problem.contains("A.java:2"))
                .anyMatch(problem -> problem.contains("b.sql:1"));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.NoOneXRulesTest.aMissingRootIsAProblemForTheRetiredNames()")
    @DisplayName("OPK-017 a root that does not exist is a problem for the retired request key rule too")
    void aMissingRootIsAProblemForTheRetiredNames() {
        assertThat(NoOneXRules.retiredRequestKeyText(directory.resolve("no-such-folder"))).singleElement().asString()
                .contains("no-such-folder");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.NoOneXRulesTest.retiredRequestKeyNamesAreFound()")
    @DisplayName("OPK-017 the retired names of the request key in a Java, SQL or properties file are found with file and line; the words "
            + "'request id', operationKey, OPERATION_CONFLICT and request_receipt and other file types are not")
    void retiredRequestKeyNamesAreFound() throws IOException {
        // the names are completed at run time, so this source does not hold them itself
        Files.writeString(directory.resolve("A.java"), """
                class A {
                    String request%s;
                }
                """.formatted("_id"));
        Files.writeString(directory.resolve("b.sql"), """
                -- ok
                CREATE TABLE t (batch_request%s VARCHAR(36));
                """.formatted("_id"));
        Files.writeString(directory.resolve("c.properties"), """
                param.x=the request id of a call
                param.y=uses Request%s
                """.formatted("Id"));
        Files.writeString(directory.resolve("E.java"), """
                record E(String request%s) {}
                enum F { REQUEST%s }
                """.formatted("Id", "_ID"));
        Files.writeString(directory.resolve("g.txt"), "request" + "_id\n");
        Files.writeString(directory.resolve("H.java"), "class H {\n    String operationKey = \"OPERATION_CONFLICT request_receipt\";\n}\n");

        assertThat(NoOneXRules.retiredRequestKeyText(directory)).hasSize(5)
                .anyMatch(problem -> problem.contains("A.java:2") && problem.contains("'request" + "_id'"))
                .anyMatch(problem -> problem.contains("b.sql:2") && problem.contains("'request" + "_id'"))
                .anyMatch(problem -> problem.contains("c.properties:2") && problem.contains("'Request" + "Id'"))
                .anyMatch(problem -> problem.contains("E.java:1") && problem.contains("'request" + "Id'"))
                .anyMatch(problem -> problem.contains("E.java:2") && problem.contains("'REQUEST" + "_ID'"));
    }
}
