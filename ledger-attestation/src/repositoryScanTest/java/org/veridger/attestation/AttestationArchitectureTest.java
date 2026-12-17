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
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.ModuleSources;
import org.veridger.testing.NoOneXRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;

/** ATT-020: the attestation module is plain JDK code that the hook and the server share; the shared rules over its classes and sources. */
class AttestationArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.attestation");
    private static final Path[] SOURCES = ModuleSources.allJavaRoots();
    private static final String ARCHITECTURE_TEST = "org.veridger.attestation.ArchitectureTest.";

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, ModuleSources.MAIN_JAVA, Map.of()).stream();
    }

    @ParameterizedTest
    @MethodSource("principleRules")
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "thePrincipleRuleHolds(PrincipleRules$Rule)")
    @DisplayName("the principle rules (ARC-PRN-01 .. 06, TXP-001 .. 003, no embedded profile) hold in the main code")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "onlyTheJdkCore()")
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
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "noMutableStatics()")
    @DisplayName("ATT-020 no mutable static state")
    void noMutableStatics() {
        fields().that().areStatic().should().beFinal().check(MAIN);
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "txf001_noHandMadeTransactions()")
    @DisplayName("TXF-001 (principle 4.4) no TransactionTemplate, no TransactionAspectSupport and no hand-made savepoint")
    void noHandMadeTransactions() {
        ArchitectureRules.noTransactionTemplate().check(MAIN);
        ArchitectureRules.noHandMadeTransactionControl().check(MAIN);
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "noOperatingSystemDetection()")
    @DisplayName("ARC-033 no operating system detection in the main code and the code of every test suite")
    void noOperatingSystemDetection() {
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        assertThat(SourceRules.operatingSystemDetection(SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "catchRules()")
    @DisplayName("ARC-036 catch rules: no empty catch, no broad catch, in the main code and the code of every test suite")
    void catchRules() {
        assertThat(CodingScan.catchProblems(Set.of(), null, SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "stringRules()")
    @DisplayName("ARC-037 string rules: literal first in equals, no == on strings, no string switch, no intern(), no new String(")
    void stringRules() {
        assertThat(CodingScan.stringProblems(Set.of(), SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "arc1x01_noClassNamedAfterOneX()")
    @DisplayName("ARC-1X-01 / M1X-005 no class or package of the module is named after 1.x")
    void noClassNamedAfterOneX() {
        NoOneXRules.noClassNamedAfterOneX().check(MAIN);
    }

    @Test
    @VeridgerCase(kind = "MIG", testRef = ARCHITECTURE_TEST + "arc1x02_noDependencyOnTheMigrationTool()")
    @DisplayName("ARC-1X-02 / M1X-005 no class of the module depends on the migration tool")
    void noDependencyOnTheMigrationTool() {
        NoOneXRules.noDependencyOnTheMigrationTool().check(MAIN);
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "arc1x03_noOneXTextInMainSources()")
    @DisplayName("ARC-1X-03 / M1X-005 no main source or resource of the module names 1.x")
    void noOneXTextInMainSources() {
        assertThat(NoOneXRules.oneXTextInMainSources()).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "opk017_noRetiredRequestKeyName()")
    @DisplayName("OPK-017 no main source or resource of the module uses a retired name of the request key: the key of a write is the "
            + "operationKey")
    void noRetiredRequestKeyName() {
        assertThat(NoOneXRules.retiredRequestKeyTextInMainSources()).isEmpty();
    }
}
