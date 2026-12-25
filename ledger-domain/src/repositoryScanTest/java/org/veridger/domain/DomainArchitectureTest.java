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
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.archfixture.BadCode;
import org.veridger.archfixture.Side;
import org.veridger.archfixture.SwitchOverEnum;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.VisibleText;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;
import org.veridger.testing.TestSources;

/** The domain is plain Java and Spring Data mapping: the shared rules over its classes and sources, and the controls that show the rules find what they are made for. */
@VeridgerKind("UNIT")
class DomainArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.domain");

    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, MAIN_JAVA, PRINCIPLE_ALLOWED).stream();
    }

    /** Principle rule allow list for this module (key to reason). The domain module allows nothing. */
    private static final Map<String, Map<String, String>> PRINCIPLE_ALLOWED = Map.of();

    @ParameterizedTest
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2937")
    @MethodSource("principleRules")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @DisplayName("ARC-001 / ARC-004: the compiled classes do not need Lombok (it is used at compile time only) and start no process, and the build file has no --add-opens or --enable-preview")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2129")
    void arc001_002_004_classesDoNotNeedLombokAndStartNoProcess() {
        ArchitectureRules.noLombok().check(MAIN);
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

    @DisplayName("ARC-018 / ARC-019 / ARC-024: no thread local, static fields are final, no ambient time")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2131")
    void arc018_019_024_noThreadLocalNoAmbientTime() {
        ArchitectureRules.noThreadLocalAndNoMutableStatics().check(MAIN);
        ArchitectureRules.staticFieldsAreFinal().check(MAIN);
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

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2119")
    void arc033_noOperatingSystemDetectionInMainAndTest() {
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        assertThat(SourceRules.operatingSystemDetection(TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2128")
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
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2124")
    void negativeControl_theModelRuleSkipsGeneratedClassesButRefusesAHandWrittenPlainClass() {
        JavaClasses fixture = ArchitectureRules.classesWithTests("org.veridger.archfixture");
        assertThat(Stream.of(Side.values()).map(SwitchOverEnum::new).map(SwitchOverEnum::sign))
                .as("the switch of the fixture covers the enum").containsExactly(-1, 1);
        assertThat(fixture.contain(SwitchOverEnum.class.getName() + "$1")).as("javac made the switch map").isTrue();

        String report = String.join("\n", ArchitectureRules.modelTypesAreRecordsEnumsOrInterfaces("org.veridger.archfixture")
                .evaluate(fixture).getFailureReport().getDetails());
        assertThat(report).as("the handwritten plain class is refused").contains(BadCode.class.getName());
        assertThat(report).as("the generated switch map and the records are not")
                .doesNotContain(SwitchOverEnum.class.getSimpleName());
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2136")
    void negativeControl_theRulesDetectBadCode() {
        // every sample is given to its rule alone, so one violation never stands in for another
        Map<ArchRule, List<Class<?>>> refused = Map.of(
                ArchitectureRules.noProcessExecution(),
                List.of(BadCode.Run.class, BadCode.ExecTwoArg.class, BadCode.ExecThreeArg.class),
                ArchitectureRules.noStandardStreamsAndOtherLoggers(),
                List.of(BadCode.Shout.class, BadCode.Trace.class, BadCode.TraceReference.class),
                ArchitectureRules.noAmbientTime(),
                List.of(BadCode.AmbientNow.class, BadCode.AmbientLocal.class, BadCode.AmbientOffset.class,
                        BadCode.DefaultZone.class, BadCode.DefaultTimeZone.class, BadCode.OldDate.class, BadCode.Millis.class),
                ArchitectureRules.noThreadLocalAndNoMutableStatics(), List.of(BadCode.Local.class),
                ArchitectureRules.staticFieldsAreFinal(), List.of(BadCode.MutableCounter.class));
        refused.forEach((rule, samples) -> assertThat(samples).allSatisfy(sample -> assertThat(
                rule.evaluate(ArchitectureRules.classesOf(sample)).hasViolation())
                .as("%s refuses %s", rule.getDescription(), sample.getSimpleName()).isTrue()));
        assertThat(ArchitectureRules.noAmbientTime().evaluate(ArchitectureRules.classesOf(BadCode.ClockNow.class))
                .hasViolation()).as("the time of a clock is allowed").isFalse();
    }
}
