// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;

/**
 * What {@code ledger-test-format} alone promises. The rules that every module keeps (the principles, the source rules, no operating
 * system detection, no static state) are applied to it with the others in {@code ledger-arch-checks}.
 */
@VeridgerKind("UNIT")
class TestFormatArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.testformat");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7873")
    @Test
    @DisplayName("the files of tests are read without a database, without Spring and without the server, so a client PC can read them")
    void theFormatNeedsNothingOfTheServer() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.sql..", "javax.sql..", "org.springframework..",
                "org.veridger.application..", "org.veridger.database..").check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7875")
    @Test
    @DisplayName("the readers and writers start no process, write to no standard stream and read no clock")
    void theFormatOnlyReadsAndWrites() {
        ArchitectureRules.noProcessExecution().check(MAIN);
        ArchitectureRules.noStandardStreamsAndOtherLoggers().check(MAIN);
        ArchitectureRules.noAmbientTime().check(MAIN);
    }
}
