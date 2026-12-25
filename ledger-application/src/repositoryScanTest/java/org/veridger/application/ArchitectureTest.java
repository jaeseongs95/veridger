// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.lang.ArchRule;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.application.history.HistoryWriter;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;
import org.veridger.testing.TestSources;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The ARC rules that apply to the application module (the shared rules come from the attestation test fixtures). */
@VeridgerKind("UNIT")
class ArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.application");
    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, MAIN_JAVA, Map.of()).stream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2878")
    @DisplayName("TXA-03 / TXD-006: the principle rule holds")
    @ParameterizedTest
    @MethodSource("principleRules")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    /** One rule of the catalogue under its ID. */
    private record Rule(String id, ArchRule rule) {
        @Override
        public String toString() {
            return id;
        }
    }

    private static final DescribedPredicate<JavaMethodCall> INSERTS_HISTORY = DescribedPredicate.describe(
            "inserts into the history", call -> Set.of("insert", "insertAll").contains(call.getTarget().getName())
                    && call.getTargetOwner().isAssignableTo(HistoryRepository.class));

    static Stream<Rule> rules() {
        return Stream.of(
                new Rule("ARC-001 the compiled classes do not need Lombok (it is used at compile time only)", ArchitectureRules.noLombok()),
                new Rule("ARC-004 no process execution", ArchitectureRules.noProcessExecution()),
                new Rule("ARC-006 no standard streams, SLF4J only", ArchitectureRules.noStandardStreamsAndOtherLoggers()),
                new Rule("ARC-018 no ThreadLocal", ArchitectureRules.noThreadLocalAndNoMutableStatics()),
                new Rule("ARC-018 static fields are final", ArchitectureRules.staticFieldsAreFinal()),
                new Rule("ARC-019/024 no ambient time", ArchitectureRules.noAmbientTime()),
                new Rule("ARC-033 no operating system detection", ArchitectureRules.noOperatingSystemDetection()),
                new Rule("ARC-009 the application does not reach into schema or driver code of the database module",
                        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                                "org.veridger.database.schema..", "org.veridger.database.driver..")),
                new Rule("ARC-012 JDBC clients only in the repository package", noClasses().should()
                        .dependOnClassesThat().haveFullyQualifiedName("org.springframework.jdbc.core.simple.JdbcClient")
                        .orShould().dependOnClassesThat().haveFullyQualifiedName(
                                "org.springframework.jdbc.core.JdbcTemplate")
                        .orShould().dependOnClassesThat().haveFullyQualifiedName(
                                "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate")),
                new Rule("ARC-039 no retry of a transaction method (principle 4.4: a lost race is decided by the affected "
                        + "rows of a conditional statement, never by running the transaction again)", noClasses().should()
                        .dependOnClassesThat().resideInAnyPackage("org.springframework.resilience..",
                                "org.springframework.retry..")),
                new Rule("ARC-013 no TransactionTemplate", noClasses().should().dependOnClassesThat()
                        .haveFullyQualifiedName("org.springframework.transaction.support.TransactionTemplate")),
                new Rule("TXF-001 no TransactionAspectSupport and no hand-made savepoint (principle 4.4: no nested write "
                        + "either, see TXP-001)", ArchitectureRules.noHandMadeTransactionControl()),
                new Rule("ARC-013 @Transactional only on services", noClasses().that().areNotAnnotatedWith(
                        Service.class).should().beAnnotatedWith(Transactional.class)),
                new Rule("ARC-011 only the history writer inserts history rows", noClasses().that()
                        .doNotHaveFullyQualifiedName(HistoryWriter.class.getName()).should()
                        .callMethodWhere(INSERTS_HISTORY)),
                new Rule("ARC-029 no JPA", noClasses().should().dependOnClassesThat().resideInAnyPackage(
                        "jakarta.persistence..", "org.hibernate.orm..", "org.springframework.data.jpa..")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2879")
    @ParameterizedTest
    @MethodSource("rules")
    void theRuleHolds(Rule rule) {
        rule.rule().check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0738")
    @Test
    @DisplayName("ARC-013: every service declares its transaction once, at class level")
    void servicesAreTransactionalOnTheClass() {
        classes().that().areAnnotatedWith(Service.class).should().beAnnotatedWith(Transactional.class).check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0740")
    @Test
    @DisplayName("ARC-036 catch rules: no empty catch, no broad catch")
    void arc036_catchRules() {
        assertThat(CodingScan.catchProblems(Set.of(), null, TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0736")
    @Test
    @DisplayName("ARC-037 string rules: literal first in equals, no == against a string literal")
    void arc037_stringRules() {
        assertThat(CodingScan.stringProblems(TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0733")
    @Test
    @DisplayName("ARC-032/033 and the text part of ARC-002: no vendor name, no operating system detection, no --add-opens or --enable-preview in the build file")
    void sourceRules() {
        assertThat(SourceRules.vendorNames(MAIN_JAVA)).isEmpty();
        assertThat(SourceRules.operatingSystemDetection(TestSources.mainAndTestJavaRoots())).isEmpty();
        assertThat(SourceRules.forbiddenBuildSwitches(List.of(Path.of("build.gradle.kts")))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0729")
    @Test
    @DisplayName("ARC-038: every owner operation of the services names its actor; only the explicitly allowed server sign-in revocation uses the system actor")
    void arc038_ownerOperationsNameTheirActor() throws java.io.IOException {
        Map<Class<?>, Set<String>> operationsByService = Map.of(
                org.veridger.application.admin.GrantService.class, Set.of("grant", "revoke", "syncProjectScopes"),
                org.veridger.application.admin.CommonCodeService.class, Set.of("set", "seed"));
        for (Map.Entry<Class<?>, Set<String>> entry : operationsByService.entrySet()) {
            Class<?> service = entry.getKey();
            Set<String> matched = new java.util.HashSet<>();
            for (java.lang.reflect.Method method : service.getDeclaredMethods()) {
                if (java.lang.reflect.Modifier.isPublic(method.getModifiers())
                        && entry.getValue().contains(method.getName())) {
                    matched.add(method.getName());
                    assertThat(method.getParameterTypes()).as(method.toString())
                            .contains(org.veridger.domain.value.OwnerIdentity.class);
                }
            }
            assertThat(matched)
                    .as("every expected owner operation on %s must exist", service.getSimpleName())
                    .containsExactlyInAnyOrderElementsOf(entry.getValue());
        }
        Pattern systemConst = Pattern.compile("\"system\"");
        Pattern ownerIdentityOf = Pattern.compile("OwnerIdentity\\.of\\s*\\(");
        Set<String> allowedSystemActorFiles = Set.of("AdminSessionService.java");
        try (Stream<Path> files = java.nio.file.Files.walk(MAIN_JAVA)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = java.nio.file.Files.readString(file);
                assertThat(source).as(file.toString()).doesNotContain("OwnerIdentity.SYSTEM")
                        .doesNotContain("OwnerIdentity.of(\"system\")");
                if (!allowedSystemActorFiles.contains(file.getFileName().toString())) {
                    assertThat(ownerIdentityOf.matcher(source).find() && systemConst.matcher(source).find())
                            .as("%s must not construct a system OwnerIdentity via a constant", file)
                            .isFalse();
                }
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0739")
    @Test
    @DisplayName("the kind of the file system (POSIX, ACL, DOS) is asked in ledger-files only")
    void fileSystemCapabilityIsProbedInFilesOnly() {
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0734")
    @Test
    @DisplayName("work-rule lock holders never pin or mutate project rows after acquiring rule locks")
    void workRuleLockHoldersNeverPinProject() {
        noClasses().that().haveFullyQualifiedName(org.veridger.application.workrule.WorkRuleSetService.class.getName())
                .or().haveFullyQualifiedName(org.veridger.application.workrule.WorkRuleDraftService.class.getName())
                .or().haveFullyQualifiedName(org.veridger.application.workrule.WorkRulePublishService.class.getName())
                .should().dependOnClassesThat()
                .haveFullyQualifiedName(org.veridger.application.gate.ProjectPinner.class.getName())
                .check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0726")
    @Test
    @DisplayName("work-rule gates, ack, and readers never depend on WorkRuleMutationRepository (no head lock)")
    void workRuleGatesAndAckNeverMutateHead() {
        noClasses().that().haveFullyQualifiedName(org.veridger.application.workrule.WorkRuleAckGate.class.getName())
                .or().haveFullyQualifiedName(org.veridger.application.write.WorkRuleCheckGate.class.getName())
                .or().haveFullyQualifiedName(org.veridger.application.write.RulesAckOperation.class.getName())
                .or().haveFullyQualifiedName(org.veridger.application.workrule.WorkRuleReadService.class.getName())
                .or().haveFullyQualifiedName(org.veridger.application.workrule.WorkRuleNoticeService.class.getName())
                .or().haveFullyQualifiedName(org.veridger.application.workrule.RuleDraftsService.class.getName())
                .should().dependOnClassesThat()
                .haveFullyQualifiedName(org.veridger.database.repository.WorkRuleMutationRepository.class.getName())
                .check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0730")
    @Test
    @DisplayName("delegated work-rule tools never depend on WorkRuleSetService")
    void delegatedWorkRuleToolsNeverTouchSharedSetServices() {
        noClasses().that().haveFullyQualifiedName(org.veridger.application.workrule.RuleDraftsService.class.getName())
                .or().haveFullyQualifiedName(org.veridger.application.write.RuleDecideOperation.class.getName())
                .or().haveFullyQualifiedName(org.veridger.application.write.RulesPublishOperation.class.getName())
                .should().dependOnClassesThat()
                .haveFullyQualifiedName(org.veridger.application.workrule.WorkRuleSetService.class.getName())
                .check(MAIN);
    }
}
