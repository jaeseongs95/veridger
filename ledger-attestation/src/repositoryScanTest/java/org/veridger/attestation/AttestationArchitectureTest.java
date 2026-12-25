// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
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

/** ATT-020: the attestation module is plain JDK code that the hook and the server share; the shared rules over its classes and sources. */
@VeridgerKind("UNIT")
class AttestationArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.attestation");
    private static final Path[] SOURCES = ModuleSources.allJavaRoots();
    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, ModuleSources.MAIN_JAVA, Map.of()).stream();
    }

    @ParameterizedTest
    @MethodSource("principleRules")
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1745")
    @DisplayName("the principle rules hold in the main code")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1748")
    @DisplayName("ATT-020 the module uses no network, file, process, reflection, JDBC, Spring, Jackson or other module of the product")
    void onlyTheJdkCore() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.net..", "javax.net..", "java.nio.file..",
                        "java.nio.channels..", "java.sql..", "javax.sql..", "java.lang.reflect..", "java.lang.foreign..",
                        "org.springframework..", "tools.jackson..", "com.fasterxml..", "org.veridger.domain..", "org.veridger.database..",
                        "org.veridger.application..", "org.veridger.hook..", "org.veridger.mcp..", "lombok..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.System")
                .check(MAIN);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1742")
    @DisplayName("ATT-020 no mutable static state")
    void noMutableStatics() {
        fields().that().areStatic().should().beFinal().check(MAIN);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1746")
    @DisplayName("ARC-033 no operating system detection in the main code and the code of every test suite")
    void noOperatingSystemDetection() {
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        assertThat(SourceRules.operatingSystemDetection(SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1743")
    @DisplayName("ARC-036 catch rules: no empty catch, no broad catch, in the main code and the code of every test suite")
    void catchRules() {
        assertThat(CodingScan.catchProblems(Set.of(), null, SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1740")
    @DisplayName("ARC-037 string rules: literal first in equals, no == on strings")
    void stringRules() {
        assertThat(CodingScan.stringProblems(SOURCES)).isEmpty();
    }
}
