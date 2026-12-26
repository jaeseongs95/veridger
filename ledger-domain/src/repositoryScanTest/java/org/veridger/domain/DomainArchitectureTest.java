// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.type;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.nameMatching;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.VisibleText;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.SourceRules;

/**
 * The domain is plain Java and Spring Data mapping: the rules that it chooses or that are its own. The rules that every module
 * keeps are checked for all of them in {@code ledger-arch-checks}.
 */
@VeridgerKind("UNIT")
class DomainArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.domain");

    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    @DisplayName("ARC-004: the classes start no process, and the build file has no --add-opens or --enable-preview")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2129")
    void arc002_004_classesStartNoProcess() {
        ArchitectureRules.noProcessExecution().check(MAIN);
        assertThat(SourceRules.forbiddenBuildSwitches(List.of(Path.of("build.gradle.kts")))).isEmpty();
    }

    @DisplayName("ARC-006: no standard streams, SLF4J only")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2125")
    void arc006_noStandardStreams() {
        ArchitectureRules.noStandardStreamsAndOtherLoggers().check(MAIN);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2134")
    @DisplayName("TXF-001 (principle 4.4) no TransactionTemplate, no TransactionAspectSupport and no hand-made savepoint in any module")
    void txf001_noHandMadeTransactions() {
        ArchitectureRules.noTransactionTemplate().check(MAIN);
        ArchitectureRules.noHandMadeTransactionControl().check(MAIN);
    }

    @DisplayName("ARC-019 / ARC-024: no ambient time")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2131")
    void arc019_024_noAmbientTime() {
        ArchitectureRules.noAmbientTime().check(MAIN);
    }

    @DisplayName("DOM-035: every time component of an aggregate is an Instant: no other java.time type, no Date, and every component named at or ...At")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2132")
    void dom035_everyInstantOfAnAggregateIsAnInstant() {
        assertThat(MAIN.stream().filter(type -> "org.veridger.domain.model".equals(type.getPackageName()))
                .flatMap(type -> type.getFields().stream())
                .anyMatch(field -> field.getRawType().isEquivalentTo(Instant.class)))
                .as("the rule is not vacuous: the aggregates hold instants").isTrue();
        fields().that().areDeclaredInClassesThat().resideInAPackage("org.veridger.domain.model")
                .and().haveRawType(JavaClass.Predicates.resideInAPackage("java.time"))
                .should().haveRawType(Instant.class).check(MAIN);
        fields().that().areDeclaredInClassesThat().resideInAPackage("org.veridger.domain.model")
                .and().haveNameMatching("(.*At|at)")
                .should().haveRawType(Instant.class).check(MAIN);
        noFields().that().areDeclaredInClassesThat().resideInAPackage("org.veridger.domain.model")
                .should().haveRawType(java.util.Date.class).orShould().haveRawType(java.sql.Timestamp.class).check(MAIN);
    }

    @DisplayName("ARC-022 / DOM-035: aggregates are records, enums or interfaces without boolean or zone-bearing time components")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2133")
    void arc022_dom035_aggregatesAreRecordsWithoutBooleansOrLocalTime() {
        ArchitectureRules.modelTypesAreRecordsEnumsOrInterfaces().check(MAIN);
        ArchitectureRules.aggregatesHaveNoBooleanNorLocalTime().check(MAIN);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7884")
    @DisplayName("what is blank, what is trimmed and which characters are refused is decided by VisibleText alone: no other class has a rule of its own")
    void theTextRuleIsInOnePlace() {
        // the text of a JSON document is a machine format: the parser reads its white space
        noClasses().that().doNotBelongToAnyOf(VisibleText.class, JsonDocument.class)
                .should().callMethodWhere(target(owner(type(String.class))).and(target(nameMatching("strip\\w*|trim|isBlank"))))
                .orShould().callMethodWhere(target(owner(type(Character.class))).and(target(nameMatching("getType|isWhitespace|isSpaceChar|isISOControl"))))
                .check(MAIN);
    }

    @DisplayName("ARC-032: no vendor names")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2123")
    void arc032_noVendorNames() {
        assertThat(SourceRules.vendorNames(MAIN_JAVA)).isEmpty();
    }
}
