// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.ModuleSources;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;

/** The architecture, principle and source rules of {@code ledger-test-format}, over its classes and the sources of every suite. */
@VeridgerKind("UNIT")
class TestFormatArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.testformat");
    private static final Path[] SOURCES = ModuleSources.allJavaRoots();

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, ModuleSources.MAIN_JAVA, Map.of()).stream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7873")
    @Test
    @DisplayName("the files of tests are read without a database, without Spring and without the server, so a client PC can read them")
    void theFormatNeedsNothingOfTheServer() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.sql..", "javax.sql..", "org.springframework..",
                "org.veridger.application..", "org.veridger.database..").check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7874")
    @ParameterizedTest
    @MethodSource("principleRules")
    @DisplayName("the principle rules hold in the main code")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7875")
    @Test
    @DisplayName("no Lombok at run time, no process, no standard stream, no mutable static, no ambient time and no operating system "
            + "detection")
    void coreArchitectureRulesHold() {
        ArchitectureRules.noLombok().check(MAIN);
        ArchitectureRules.noProcessExecution().check(MAIN);
        ArchitectureRules.noStandardStreamsAndOtherLoggers().check(MAIN);
        ArchitectureRules.noThreadLocalAndNoMutableStatics().check(MAIN);
        ArchitectureRules.staticFieldsAreFinal().check(MAIN);
        ArchitectureRules.noAmbientTime().check(MAIN);
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        assertThat(SourceRules.operatingSystemDetection(SOURCES)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7876")
    @Test
    @DisplayName("the catch and string rules hold in the main code and the code of every suite")
    void codingScanRulesHold() {
        assertThat(CodingScan.catchProblems(Set.of(), "test format", SOURCES)).isEmpty();
        assertThat(CodingScan.stringProblems(SOURCES)).isEmpty();
    }
}
