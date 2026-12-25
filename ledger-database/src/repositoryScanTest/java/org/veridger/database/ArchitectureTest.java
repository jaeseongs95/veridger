// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.TryCatchBlock;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;
import org.veridger.testing.TestSources;
import java.util.Map;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The ARC rules that apply to the database module (the shared rules come from the domain test fixtures). */
@VeridgerKind("UNIT")
class ArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.database");
    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    /** Principle rule allow list for this module (key to reason). */
    private static final Map<String, Map<String, String>> PRINCIPLE_ALLOWED = Map.of(
            PrincipleRules.OPTIONAL_STORED, Map.of(
                    "LedgerJdbcConfiguration.jdbcMappingContext",
                    "it overrides AbstractJdbcConfiguration.jdbcMappingContext of Spring Data JDBC, whose signature takes an "
                            + "Optional<NamingStrategy>; an override cannot change the type of a parameter"));

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, MAIN_JAVA, PRINCIPLE_ALLOWED).stream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6472")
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

    static Stream<Rule> rules() {
        return Stream.of(
                new Rule("ARC-001 the compiled classes do not need Lombok (it is used at compile time only)", ArchitectureRules.noLombok()),
                new Rule("ARC-004 no process execution", ArchitectureRules.noProcessExecution()),
                new Rule("ARC-006 no standard streams, SLF4J only", ArchitectureRules.noStandardStreamsAndOtherLoggers()),
                new Rule("ARC-018 no ThreadLocal", ArchitectureRules.noThreadLocalAndNoMutableStatics()),
                new Rule("ARC-018 static fields are final", ArchitectureRules.staticFieldsAreFinal()),
                new Rule("ARC-019/024 no ambient time", ArchitectureRules.noAmbientTime()),
                // The configuration of a second data source makes the JdbcClient of that data source (principle 3.9): the
                // application account of the check of setup (ApplicationAccountConfiguration). A second class is a finding.
                new Rule("ARC-012 JDBC clients only in the repository package, but the second-data-source configuration",
                        noClasses().that()
                        .resideOutsideOfPackage("org.veridger.database.repository..")
                        .and().doNotHaveFullyQualifiedName("org.veridger.database.driver.ApplicationAccountConfiguration")
                        .should().dependOnClassesThat()
                        .haveFullyQualifiedName("org.springframework.jdbc.core.simple.JdbcClient")
                        .orShould().dependOnClassesThat().haveFullyQualifiedName(
                                "org.springframework.jdbc.core.JdbcTemplate")
                        .orShould().dependOnClassesThat().haveFullyQualifiedName(
                                "org.springframework.jdbc.core.JdbcOperations")
                        .orShould().dependOnClassesThat().haveFullyQualifiedName(
                                "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate")),
                // the transaction boundary is a service (principle 4.4): the services of this module are the one that applies a
                // schema file (SchemaFileApplier) and the one that applies the grants (GrantApplier, TXF-005); the repositories join the transaction of their caller. Not even the id
                // allocator carries @Transactional (it refuses a call without a transaction itself).
                new Rule("ARC-013 @Transactional on no class here but a @Service",
                        ArchitectureRules.transactionalOnlyOnServiceClasses()),
                new Rule("ARC-013 @Transactional on no method here but a method of a @Service",
                        ArchitectureRules.transactionalOnlyOnServiceMethods()),
                new Rule("ARC-027 DriverManager, class loaders and the pool only in the driver package",
                        noClasses().that().resideOutsideOfPackage("org.veridger.database.driver..").should()
                                .dependOnClassesThat().haveFullyQualifiedName("java.sql.DriverManager")
                                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.net.URLClassLoader")
                                .orShould().dependOnClassesThat().resideInAPackage("com.zaxxer.hikari..")
                                .orShould().dependOnClassesThat().haveFullyQualifiedName(
                                        "org.springframework.jdbc.datasource.SimpleDriverDataSource")),
                // principle 4.4: nothing opens a transaction by hand, no exception: the file of the migrator is a @Transactional
                // method of a service
                new Rule("TXD-005 no TransactionTemplate here", ArchitectureRules.noTransactionTemplate()),
                new Rule("TXF-001 no TransactionAspectSupport and no hand-made savepoint here",
                        ArchitectureRules.noHandMadeTransactionControl()),
                // principles 3.9 and 4.4: no JdbcClient.create, no new TransactionTemplate, no new DataSourceTransactionManager
                // outside a @Configuration class (TXD-010), no exception
                new Rule("TXD-010 no own JDBC plumbing outside a @Configuration class",
                        ArchitectureRules.noOwnJdbcPlumbing()),
                new Rule("ARC-027 DriverManager nowhere", noClasses().should().dependOnClassesThat()
                        .haveFullyQualifiedName("java.sql.DriverManager")),
                new Rule("ARC-029 no JPA", noClasses().should().dependOnClassesThat().resideInAnyPackage(
                        "jakarta.persistence..", "org.hibernate..", "org.springframework.data.jpa..")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6473")
    @DisplayName("TXD-003: the rule holds")
    @ParameterizedTest
    @MethodSource("rules")
    void theRuleHolds(Rule rule) {
        rule.rule().check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6474")
    @Test
    @DisplayName("ARC-011: the history repository can insert and read, nothing else")
    void historyIsInsertAndReadOnly() {
        assertThat(Stream.of(HistoryRepository.class.getMethods()).map(Method::getName).collect(
                java.util.stream.Collectors.toSet())).containsExactlyInAnyOrder("insert", "insertAll", "findById",
                "findByIdIn", "findByEntityAndEntityIdOrderById");
        assertThat(HistoryRepository.class.getInterfaces()).extracting(Class::getSimpleName)
                .containsExactlyInAnyOrder("Repository", "Insertable");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6475")
    @Test
    @DisplayName("OPK-025: the receipt repository inserts and reads by author and operation key, nothing else (the @Id of Receipt "
            + "names the operation key only, while the primary key of the table is the pair, so no save, findById or deleteById by one key)")
    void receiptsAreInsertAndReadByTheAuthorAndKeyOnly() {
        Class<?> receipts = org.veridger.database.repository.ReceiptRepository.class;
        assertThat(Stream.of(receipts.getMethods()).map(Method::getName).collect(java.util.stream.Collectors.toSet()))
                .containsExactlyInAnyOrder("insert", "insertAll", "findByAuthorIdAndOperationKey");
        assertThat(receipts.getInterfaces()).extracting(Class::getSimpleName)
                .containsExactlyInAnyOrder("Repository", "Insertable");
    }

    /** A class with a code unit that has a catch block for {@code throwable}. */
    private static ArchCondition<JavaClass> notCatchSqlException() {
        String throwable = "java.sql.SQLException";
        return new ArchCondition<>("not catch " + throwable) {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                for (JavaCodeUnit unit : type.getCodeUnits()) {
                    for (TryCatchBlock block : unit.getTryCatchBlocks()) {
                        for (JavaClass caught : block.getCaughtThrowables()) {
                            if (throwable.equals(caught.getName())) {
                                events.add(SimpleConditionEvent.violated(unit,
                                        unit.getFullName() + " catches " + throwable));
                            }
                        }
                    }
                }
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6477")
    @Test
    @DisplayName("ARC-036 catch rules: no SQLException catch outside the driver boundary, no empty catch, no broad catch")
    void arc036_catchRules() {
        classes().that().resideOutsideOfPackage("org.veridger.database.driver..")
                .should(notCatchSqlException()).check(MAIN);
        assertThat(CodingScan.catchProblems(Set.of(), "driver", TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6478")
    @Test
    @DisplayName("ARC-037 string rules: literal first in equals, no == against a string literal")
    void arc037_stringRules() {
        assertThat(CodingScan.stringProblems(TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6479")
    @Test
    @DisplayName("ARC-032/033 and the text part of ARC-002: no vendor name, no operating system detection, no --add-opens or --enable-preview in the build file")
    void sourceRules() {
        assertThat(SourceRules.vendorNames(MAIN_JAVA)).isEmpty();
        assertThat(SourceRules.operatingSystemDetection(TestSources.mainAndTestJavaRoots())).isEmpty();
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(MAIN);
        assertThat(SourceRules.forbiddenBuildSwitches(List.of(Path.of("build.gradle.kts")))).isEmpty();
    }
}
