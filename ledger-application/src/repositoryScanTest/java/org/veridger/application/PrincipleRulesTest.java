// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.principlefixture.Clean;
import org.veridger.application.principlefixture.Planted;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.PrincipleRules.Finding;

/**
 * ARC-PRN-07: each rule of the development principles (ARC-PRN-01 to 06) finds exactly what is planted for it, in
 * {@link Planted} (bytecode rules) and in temporary sources (source rules), and nothing of the clean counterparts;
 * and the allow list works as it is meant to (a reason, and an entry that is used).
 */
@VeridgerKind("UNIT")
class PrincipleRulesTest {

    /** Every class of the fixture, the planted ones and the clean ones. */
    private static final JavaClasses FIXTURE = ArchitectureRules.classesWithTests("org.veridger.application.principlefixture");
    private static final JavaClasses CLEAN = ArchitectureRules.classesOf(Clean.Wiring.class, Clean.Answer.class,
            Clean.Mapped.class, Clean.Registrations.class, Clean.ReadsOnly.class);

    @TempDir
    Path sources;

    private static List<String> keys(List<Finding> findings) {
        return findings.stream().map(Finding::key).toList();
    }

    /**
     * The rule finds every planted sample when it is given that sample alone, so one violation never stands in for another; of the
     * whole fixture it finds these samples and nothing else, and of the clean classes nothing.
     *
     * @param planted the samples of the rule and the key each is found by
     */
    private static void assertFindsOnly(Function<JavaClasses, List<Finding>> rule, Map<Class<?>, String> planted) {
        planted.forEach((sample, key) -> assertThat(keys(rule.apply(ArchitectureRules.classesOf(sample))))
                .as(sample.getSimpleName()).containsOnly(key));
        assertThat(keys(rule.apply(FIXTURE))).hasSameElementsAs(planted.values());
        assertThat(rule.apply(CLEAN)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1266")
    @Test
    @DisplayName("ARC-PRN-01 a @Bean method of our own type is found, one of an external type is not")
    void beanOfOwnType() {
        assertFindsOnly(PrincipleRules::beanMethodsOfOwnTypes, Map.of(Planted.Wiring.class, "Planted$Wiring.takenApart"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1262")
    @Test
    @DisplayName("ARC-PRN-02 an Optional field and an Optional parameter are found, an Optional answer is not")
    void optionalStored() {
        assertFindsOnly(PrincipleRules::optionalStoredOrPassed, Map.of(Planted.Stored.class, "Planted$Stored.maybe",
                Planted.Passed.class, "Planted$Passed.accept"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1264")
    @Test
    @DisplayName("ARC-PRN-03 Optional.get() is found, map and orElse are not")
    void optionalGet() {
        assertFindsOnly(PrincipleRules::optionalGet, Map.of(Planted.TakenApart.class, "Planted$TakenApart.get"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1263")
    @Test
    @DisplayName("ARC-PRN-05 a transaction that writes a file, itself, through a method of ours or in a lambda it holds, is found, and so is one that a TransactionTemplate runs (TXF-006); one that only reads is not")
    void fileWriteInTransaction() {
        assertFindsOnly(PrincipleRules::fileWritesInTransactions, Map.of(
                Planted.DirectWrite.class, "Planted$DirectWrite.accept",
                Planted.IndirectWrite.class, "Planted$IndirectWrite.accept",
                Planted.WriteInALambda.class, "Planted$WriteInALambda.apply",
                Planted.WriteInATemplate.class, "Planted$WriteInATemplate.accept"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1261")
    @Test
    @DisplayName("TXF-006 the rules that refuse a hand-made transaction find a TransactionTemplate and the savepoint of TransactionAspectSupport where they are planted, and nothing in the clean class")
    void handMadeTransactions() {
        Map<ArchRule, Class<?>> refused = Map.of(
                ArchitectureRules.noTransactionTemplate(), Planted.WriteInATemplate.class,
                ArchitectureRules.noHandMadeTransactionControl(), Planted.SavepointByHand.class);
        refused.forEach((rule, sample) -> {
            assertThat(rule.evaluate(ArchitectureRules.classesOf(sample)).hasViolation())
                    .as("%s refuses %s", rule.getDescription(), sample.getSimpleName()).isTrue();
            assertThat(rule.evaluate(CLEAN).hasViolation()).as("%s refuses a clean class", rule.getDescription()).isFalse();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1270")
    @Test
    @DisplayName("TXP-001 a @Transactional with NESTED, REQUIRES_NEW or MANDATORY is found (red on 8800df2: its four writer beans were NESTED); the default propagation is not")
    void nonDefaultPropagation() {
        assertFindsOnly(PrincipleRules::nonDefaultPropagation, Map.of(Planted.Nested.class, "Planted$Nested.run",
                Planted.RequiresNew.class, "Planted$RequiresNew.run", Planted.Mandatory.class, "Planted$Mandatory.run"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1269")
    @Test
    @DisplayName("TXP-003 a @Transactional bean named Writer, Recorder, Entry or Coordinator is found, a transactional service of another name is not")
    void transactionOnlyBean() {
        assertFindsOnly(PrincipleRules::transactionOnlyBeans, Map.of(Planted.PlantedWriter.class, "PlantedWriter",
                Planted.PlantedRecorder.class, "PlantedRecorder", Planted.PlantedEntry.class, "PlantedEntry",
                Planted.PlantedCoordinator.class, "PlantedCoordinator"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1271")
    @Test
    @DisplayName(" / TXP-002 an assignment of a column to itself (or parameterized col = :p under WHERE col = :p) in the SET clause of a SQL literal is found; a counter, a real update and text outside a literal are not")
    void lockOnlyUpdate() throws IOException {
        source("Planted.java", "class Planted { String a = \"UPDATE defect SET version = version WHERE id = :id\"; }");
        source("PlantedList.java", "class PlantedList { String a = \"UPDATE session_key SET \" + \"revoked_at = :now, note = note WHERE id = :id\"; }");
        source("PlantedParam.java", "class PlantedParam { String a = \"UPDATE spec SET project_id = :project WHERE id = :id AND project_id = :project\"; }");
        source("Clean.java", "class Clean { String a = \"UPDATE c SET n = n + 1 WHERE id = :id\"; "
                + "String b = \"UPDATE d SET a = :a, b = :b WHERE id = :id\"; "
                + "String c = \"SELECT x FROM t WHERE y = y\"; } // SET q = q");

        assertThat(keys(PrincipleRules.lockOnlyUpdates(sources))).containsExactlyInAnyOrder("Planted.java",
                "PlantedList.java", "PlantedParam.java");
    }

    private void source(String name, String text) throws IOException {
        Files.writeString(sources.resolve(name), text);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1267")
    @Test
    @DisplayName("ARC-PRN-04 orElse(null) is found (also with blanks inside); orElse of a value, a comment and a string are not")
    void orElseNull() throws IOException {
        source("Planted.java", "class Planted { Object a(java.util.Optional<String> o) { return o.orElse( null ); } }");
        source("Clean.java", "class Clean { Object a(java.util.Optional<String> o) { // o.orElse(null)\n"
                + "  String text = \"o.orElse(null)\"; return o.orElse(\"\"); } }");

        assertThat(keys(PrincipleRules.orElseNull(sources))).containsExactly("Planted.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1272")
    @Test
    @DisplayName("ARC-PRN-06 equals of two variables is found (also through calls); a literal, a constant, a type name, equalsIgnoreCase, a comment and a string are not")
    void variableEquals() throws IOException {
        source("Planted.java", "class Planted { boolean a(Object x, Object y) { return x.equals(y); } }");
        source("PlantedCalls.java", "class PlantedCalls { boolean a(Entry e, Entry f) { return e.principal().equals(f.principal()); } }");
        source("Clean.java", """
                class Clean { static final String OWNER = "o"; boolean a(String x, String y) {
                  // x.equals(y)
                  String text = "x.equals(y)";
                  return Objects.equals(x, y) || "lit".equals(x) || OWNER.equals(x) || Kind.OWNER.equals(x) || java.util.Arrays.equals(x, y)
                      || Boolean.TRUE.equals(x) || Clean.class.equals(x) || x.equalsIgnoreCase(y) || x == y; } }""");

        assertThat(keys(PrincipleRules.variableEquals(sources))).containsExactlyInAnyOrder("Planted.java",
                "PlantedCalls.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1265")
    @Test
    @DisplayName("The profile name embedded, as a profile of a configuration or a negated one, is found; the word in a comment is not")
    void embeddedProfile() throws IOException {
        source("Planted.java", "@Profile(\"!embedded\") class Planted { }");
        source("PlantedMatch.java", "class PlantedMatch { boolean a(Environment e) { return e.matchesProfiles(\"embedded\"); } }");
        source("Clean.java", "// the embedded database of the seed bundle\nclass Clean { }");

        assertThat(keys(PrincipleRules.embeddedProfile(sources))).containsExactlyInAnyOrder("Planted.java",
                "PlantedMatch.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1268")
    @Test
    @DisplayName("ARC-PRN-07 the allow list: a finding with an entry is allowed, an entry without a reason and an entry that nothing uses are problems")
    void allowList() {
        List<Finding> findings = List.of(new Finding("A.a", "found a"), new Finding("B.b", "found b"));

        assertThat(PrincipleRules.problems("ARC-PRN-01", findings, Map.of("A.a", "a reason", "B.b", "another reason")))
                .isEmpty();
        assertThat(PrincipleRules.problems("ARC-PRN-01", findings, Map.of("A.a", "a reason")))
                .singleElement().asString().contains("B.b").contains("found b");
        assertThat(PrincipleRules.problems("ARC-PRN-01", findings, Map.of("A.a", " ", "B.b", "another reason")))
                .singleElement().asString().contains("A.a").contains("no reason");
        assertThat(PrincipleRules.problems("ARC-PRN-01", findings,
                Map.of("A.a", "a reason", "B.b", "another reason", "C.c", "a reason")))
                .singleElement().asString().contains("C.c").contains("remove the entry");
    }
}
