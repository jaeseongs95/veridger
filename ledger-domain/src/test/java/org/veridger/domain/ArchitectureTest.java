// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.testing.NoOneXRules;
import org.veridger.testing.PrincipleRules;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.SourceRules;

/** ARC rules that apply to the domain module, DOM-035, and negative controls proving the rules bite. */
class ArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.domain");
    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    /** Principle rule allow list for this module (key to reason). The domain module allows nothing. */
    private static final Map<String, Map<String, String>> PRINCIPLE_ALLOWED = Map.of();

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, MAIN_JAVA, PRINCIPLE_ALLOWED).stream();
    }

    @ParameterizedTest
    @MethodSource("principleRules")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @DisplayName("ARC-001 / ARC-003 / ARC-004: no lombok no set accessible no reflection no processes")
    @Test
    void arc001_002_003_004_noLombokNoSetAccessibleNoReflectionNoProcesses() {
        ArchitectureRules.noLombok().check(MAIN);
        ArchitectureRules.noSetAccessible().check(MAIN);
        ArchitectureRules.reflectionOnlyIn().check(MAIN);
        ArchitectureRules.noProcessExecution().check(MAIN);
        assertThat(SourceRules.forbiddenBuildSwitches(List.of(Path.of("build.gradle.kts")))).isEmpty();
    }

    @DisplayName("ARC-006 / ARC-007: no streams no environment no value")
    @Test
    void arc006_007_noStreamsNoEnvironmentNoValue() {
        ArchitectureRules.noStandardStreamsAndOtherLoggers().check(MAIN);
        ArchitectureRules.noEnvironmentAccessAndValueAnnotation().check(MAIN);
    }

    @Test
    @DisplayName("TXF-001 (principle 4.4) no TransactionTemplate, no TransactionAspectSupport and no hand-made savepoint in any module")
    void txf001_noHandMadeTransactions() {
        ArchitectureRules.noTransactionTemplate().check(MAIN);
        ArchitectureRules.noHandMadeTransactionControl().check(MAIN);
    }

    @Test
    void arc008_noSwallowedExceptions() {
        assertThat(SourceRules.swallowedOrBroadCatches(MAIN_JAVA, Set.of())).isEmpty();
    }

    @Test
    void arc009_domainIsIndependent() {
        ArchitectureRules.domainIsIndependent().check(MAIN);
    }

    @DisplayName("ARC-010 / ARC-018 / ARC-019 / ARC-024: no tree models no thread local no ambient time")
    @Test
    void arc010_018_019_024_noTreeModelsNoThreadLocalNoAmbientTime() {
        ArchitectureRules.noJsonTreeModels().check(MAIN);
        ArchitectureRules.noThreadLocalAndNoMutableStatics().check(MAIN);
        ArchitectureRules.staticFieldsAreFinal().check(MAIN);
        ArchitectureRules.noAmbientTime().check(MAIN);
    }

    @DisplayName("DOM-035: every time component of an aggregate is an Instant: no other java.time type, no Date, and every component named at or ...At")
    @Test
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

    @DisplayName("ARC-022: the aggregates have no setters")
    @Test
    void arc022_aggregatesHaveNoSetters() {
        assertThat(MAIN.stream().filter(type -> "org.veridger.domain.model".equals(type.getPackageName()))
                .flatMap(type -> type.getMethods().stream()).count()).as("the rule is not vacuous").isPositive();
        noMethods().that().areDeclaredInClassesThat().resideInAPackage("org.veridger.domain.model")
                .should().haveNameMatching("set[A-Z].*").check(MAIN);
    }

    @DisplayName("ARC-022 / DOM-035: aggregates are records, enums or interfaces without boolean or zone-bearing time components")
    @Test
    void arc022_dom035_aggregatesAreRecordsWithoutBooleansOrLocalTime() {
        ArchitectureRules.modelTypesAreRecordsEnumsOrInterfaces().check(MAIN);
        ArchitectureRules.aggregatesHaveNoBooleanNorLocalTime().check(MAIN);
    }

    @DisplayName("ARC-032: no utility names no vendor names")
    @Test
    void arc025_032_noUtilityNamesNoVendorNames() {
        assertThat(SourceRules.utilityNames(MAIN_JAVA)).isEmpty();
        assertThat(SourceRules.vendorNames(MAIN_JAVA)).isEmpty();
    }

    @Test
    void arc033_noOperatingSystemDetectionInMainAndTest() {
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        assertThat(SourceRules.operatingSystemDetection(MAIN_JAVA, Path.of("src", "test", "java"))).isEmpty();
    }

    @Test
    void negativeControl_theOperatingSystemRuleDetectsTheOsName(@TempDir Path dir) throws IOException {
        // the tokens are joined at run time so that this source file does not trip the rule it tests
        String key = String.join(".", "os", "name");
        Files.writeString(dir.resolve("BadOsName.java"), "class BadOsName { String s = System.getProperty(\"" + key + "\"); }");
        String helper = "is" + "Windows";
        Files.writeString(dir.resolve("BadHelper.java"), "class BadHelper { boolean x = " + helper + "(); }");
        String sep = "path" + "Separator";
        Files.writeString(dir.resolve("BadPathSep.java"),
                "class BadPathSep { boolean x = \";\".equals(java.io.File." + sep + "); }");
        Files.writeString(dir.resolve("GoodPathSep.java"),
                "class GoodPathSep { String x = String.join(java.io.File." + sep + ", \"a\", \"b\"); }");

        List<String> detected = SourceRules.operatingSystemDetection(dir);
        assertThat(detected).hasSize(3);
        assertThat(detected).anyMatch(p -> p.contains("BadOsName.java"))
                .anyMatch(p -> p.contains("BadHelper.java"))
                .anyMatch(p -> p.contains("BadPathSep.java"))
                .noneMatch(p -> p.contains("GoodPathSep.java"));
    }

    @Test
    void negativeControl_theModelRuleSkipsGeneratedClassesButRefusesAHandWrittenPlainClass() {
        JavaClasses fixture = new ClassFileImporter().importPackages("org.veridger.archfixture");
        assertThat(fixture.contain("org.veridger.archfixture.SwitchOverEnum$1")).as("javac made the switch map").isTrue();

        String report = String.join("\n", ArchitectureRules.modelTypesAreRecordsEnumsOrInterfaces("org.veridger.archfixture")
                .evaluate(fixture).getFailureReport().getDetails());
        assertThat(report).as("the hand-written plain class is refused").contains("org.veridger.archfixture.BadCode");
        assertThat(report).as("the generated switch map and the records are not").doesNotContain("SwitchOverEnum");
    }

    @Test
    void negativeControl_theRulesDetectBadCode() {
        JavaClasses bad = new ClassFileImporter().importPackages("org.veridger.archfixture");
        assertThat(bad.contain("org.veridger.archfixture.BadCode")).isTrue();
        List<ArchRule> rules = List.of(ArchitectureRules.noSetAccessible(), ArchitectureRules.reflectionOnlyIn(),
                ArchitectureRules.noProcessExecution(), ArchitectureRules.noStandardStreamsAndOtherLoggers(),
                ArchitectureRules.noEnvironmentAccessAndValueAnnotation(), ArchitectureRules.noAmbientTime(),
                ArchitectureRules.noThreadLocalAndNoMutableStatics(), ArchitectureRules.staticFieldsAreFinal());
        for (ArchRule rule : rules) {
            assertThat(rule.evaluate(bad).hasViolation()).as(rule.getDescription()).isTrue();
        }
        // the time rule flags ambient now(), the default zones, Date and currentTimeMillis, but not now(clock)
        String report = String.join("\n", ArchitectureRules.noAmbientTime().evaluate(bad).getFailureReport()
                .getDetails());
        assertThat(report).contains("ambientNow", "ambientLocal", "ambientOffset", "defaultZone", "defaultTimeZone",
                "oldDate", "millis").doesNotContain("goodNow");
        String processReport = String.join("\n", ArchitectureRules.noProcessExecution().evaluate(bad)
                .getFailureReport().getDetails());
        assertThat(processReport).contains("run", "execTwoArg", "execThreeArg");
    }

    @Test
    @DisplayName("ARC-1X-01 / M1X-005 no class or package of the module is named after 1.x")
    void arc1x01_noClassNamedAfterOneX() {
        NoOneXRules.noClassNamedAfterOneX().check(MAIN);
    }

    @Test
    @DisplayName("ARC-1X-02 / M1X-005 no class of the module depends on the migration tool")
    void arc1x02_noDependencyOnTheMigrationTool() {
        NoOneXRules.noDependencyOnTheMigrationTool().check(MAIN);
    }

    @Test
    @DisplayName("ARC-1X-03 / M1X-005 no main source or resource of the module names 1.x")
    void arc1x03_noOneXTextInMainSources() {
        assertThat(NoOneXRules.oneXTextInMainSources()).isEmpty();
    }

    @Test
    @DisplayName("OPK-017 no main source or resource of the module uses a name of the retired request key (request_id, batch_request_id, RequestId): the key of a write is the operationKey")
    void opk017_noRetiredRequestKeyName() {
        assertThat(NoOneXRules.retiredRequestKeyTextInMainSources()).isEmpty();
    }
}
