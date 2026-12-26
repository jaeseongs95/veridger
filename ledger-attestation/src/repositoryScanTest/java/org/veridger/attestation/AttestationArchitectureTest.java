// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;

/**
 * ATT-020: the attestation module is plain JDK code that the hook and the server share. The rules that every module keeps are
 * checked for all of them in {@code ledger-arch-checks}.
 */
@VeridgerKind("UNIT")
class AttestationArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.attestation");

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
}
