// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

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
import org.veridger.principlefixture.Clean;
import org.veridger.principlefixture.CleanSpring;
import org.veridger.principlefixture.Planted;
import org.veridger.principlefixture.PlantedSpring;
import org.veridger.testing.PrincipleRules.Finding;

/**
 * ARC-PRN-07: each rule of the development principles finds exactly what is planted for it, in
 * {@link Planted} (bytecode rules) and in temporary sources (source rules), and nothing of the clean counterparts;
 * and the allow list works as it is meant to (a reason, and an entry that is used).
 */
@VeridgerKind("UNIT")
class PrincipleRulesTest {

    /** Every class of the fixture, the planted ones and the clean ones. */
    private static final JavaClasses FIXTURE = ArchitectureRules.classesWithTests("org.veridger.principlefixture");
    private static final JavaClasses CLEAN = ArchitectureRules.classesOf(Clean.Answer.class, Clean.Mapped.class,
            Clean.Registrations.class, Clean.ReadsOnly.class);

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

    private void source(String name, String text) throws IOException {
        Files.writeString(sources.resolve(name), text);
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

    private static final JavaClasses CLEAN_SPRING = ArchitectureRules.classesOf(CleanSpring.SampleBean.class,
            CleanSpring.Accumulator.class, CleanSpring.Injected.class, CleanSpring.Assembly.class, CleanSpring.Early.class,
            CleanSpring.Program.class, CleanSpring.Transactions.class);

    /** What a test may do, which the code of the product may not. */
    private static final JavaClasses CLEAN_TESTS = ArchitectureRules.classesOf(CleanSpring.Port.class, CleanSpring.Whole.class,
            CleanSpring.TestsOneBean.class, CleanSpring.HandsAClientOn.class);

    /**
     * The rule refuses every planted sample, given with the bean that the samples depend on, and nothing of the clean classes.
     */
    private static void assertRefuses(Function<JavaClasses, ArchRule> rule, Class<?>... planted) {
        for (Class<?> sample : planted) {
            JavaClasses classes = ArchitectureRules.classesOf(sample, PlantedSpring.SampleBean.class);
            assertThat(rule.apply(classes).evaluate(classes).hasViolation()).as("refuses %s", sample.getSimpleName()).isTrue();
        }
        assertThat(rule.apply(CLEAN_SPRING).evaluate(CLEAN_SPRING).getFailureReport().getDetails()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8738")
    @Test
    @DisplayName("a bean made by hand is found, also in a static method; a configuration, a condition, a main class and a factory method of the bean may make one")
    void beansAreMadeByTheContainer() {
        assertRefuses(ArchitectureRules::beansAreMadeByTheContainerOnly, PlantedSpring.MakesABean.class,
                PlantedSpring.StaticAssembly.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8825")
    @Test
    @DisplayName("a test that puts beans together by hand is found; the one bean under test with a fake is not")
    void testsAssembleNoBeans() {
        JavaClasses planted = ArchitectureRules.classesOf(PlantedSpring.AssemblesBeans.class, PlantedSpring.Whole.class,
                PlantedSpring.SampleBean.class);

        assertThat(ArchitectureRules.testsAssembleNoBeans(planted).evaluate(planted).getFailureReport().getDetails())
                .hasSize(1).allMatch(violation -> violation.contains("a part of Whole"));
        for (Class<?> fetching : List.of(PlantedSpring.AssemblesFetchedParts.class, PlantedSpring.AssemblesHelpedParts.class)) {
            JavaClasses fetched = ArchitectureRules.classesOf(fetching, PlantedSpring.PartsHelper.class,
                    PlantedSpring.Whole.class, PlantedSpring.SampleBean.class);
            assertThat(ArchitectureRules.testsAssembleNoBeans(fetched).evaluate(fetched).getFailureReport().getDetails())
                    .hasSize(1).allMatch(violation -> violation.contains("fetched from a container"));
        }
        JavaClasses asked = ArchitectureRules.classesOf(PlantedSpring.AssemblesAskedForParts.class,
                PlantedSpring.PartsScene.class, PlantedSpring.PartsContainer.class, PlantedSpring.Whole.class,
                PlantedSpring.SampleBean.class);
        assertThat(ArchitectureRules.testsAssembleNoBeans(asked).evaluate(asked).getFailureReport().getDetails())
                .hasSize(1).allMatch(violation -> violation.contains("fetched from a container"));
        assertThat(ArchitectureRules.testsAssembleNoBeans(CLEAN_TESTS).evaluate(CLEAN_TESTS).hasViolation()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8826")
    @Test
    @DisplayName("a test that calls a client, a connection or a commit of its own is found; one that hands a client on is not")
    void testsUseTheSharedTools() {
        String samples = "org.veridger.principlefixture..";
        JavaClasses planted = ArchitectureRules.classesOf(PlantedSpring.BoundToHttp.class, PlantedSpring.BoundToJdbc.class,
                PlantedSpring.CommitsAConnection.class);

        assertThat(ArchitectureRules.testsUseNoClientOfTheirOwn(samples).evaluate(planted).getFailureReport().getDetails())
                .anyMatch(violation -> violation.contains("BoundToHttp"))
                .anyMatch(violation -> violation.contains("BoundToJdbc"));
        assertThat(ArchitectureRules.testsUseNoClientOfTheirOwn(samples).evaluate(CLEAN_TESTS).hasViolation()).isFalse();
        assertThat(ArchitectureRules.testsCommitThroughTheSharedTools().evaluate(planted).hasViolation()).isTrue();
        assertThat(ArchitectureRules.testsCommitThroughTheSharedTools().evaluate(CLEAN_TESTS).hasViolation()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8739")
    @Test
    @DisplayName("a bean that makes a collaborator which takes a bean is found; a value that takes none is not")
    void beansDoNotMakeCollaborators() {
        JavaClasses planted = ArchitectureRules.classesOf(PlantedSpring.MakesACollaborator.class,
                PlantedSpring.Collaborator.class, PlantedSpring.SampleBean.class);

        assertThat(ArchitectureRules.beansDoNotMakeTheirCollaborators(planted).evaluate(planted).hasViolation()).isTrue();
        assertThat(ArchitectureRules.beansDoNotMakeTheirCollaborators(CLEAN_SPRING).evaluate(CLEAN_SPRING).hasViolation())
                .isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8740")
    @Test
    @DisplayName("a bean that fetches from the container or asks for it is found; an ObjectProvider is not")
    void beansDoNotLookUp() {
        assertRefuses(ArchitectureRules::beansDoNotLookUpBeans, PlantedSpring.Locator.class,
                PlantedSpring.AsksForTheContainer.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8741")
    @Test
    @DisplayName("a call inside a class that skips the transaction of the called method is found; one that keeps it is not")
    void selfCallsDoNotSkipTransactions() {
        assertRefuses(_ -> ArchitectureRules.transactionsAreNotBypassedBySelfCalls(), PlantedSpring.SelfCall.class,
                PlantedSpring.WriteInAReading.class, PlantedSpring.PrivateTransaction.class, PlantedSpring.SelfCallThroughAHelper.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8742")
    @Test
    @DisplayName("a commit on a connection and a transaction asked of the manager are found")
    void noCommitByHand() {
        assertRefuses(_ -> ArchitectureRules.noHandMadeCommit(), PlantedSpring.CommitsAConnection.class,
                PlantedSpring.AsksTheManager.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8743")
    @Test
    @DisplayName("a service bound to an HTTP client or to JDBC is found; a configuration is not")
    void servicesAreNotBound() {
        assertRefuses(_ -> ArchitectureRules.servicesAreNotBoundToHttpOrJdbc("org.veridger.principlefixture.."),
                PlantedSpring.BoundToHttp.class, PlantedSpring.BoundToJdbc.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8744")
    @Test
    @DisplayName("a bean that starts a thread or makes an executor is found; a configuration may make one")
    void beansStartNoThreads() {
        assertRefuses(ArchitectureRules::beansStartNoThreads, PlantedSpring.OwnExecutor.class, PlantedSpring.OwnPool.class,
                PlantedSpring.OwnThread.class, PlantedSpring.NewThread.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8745")
    @Test
    @DisplayName("a sleep that repeats or is handed on is found; one delay in straight code is not")
    void handMadeWaits() throws IOException {
        source("PlantedLoop.java", "class PlantedLoop { void a() throws Exception { while (true) { Thread.sleep(1); } } }");
        source("PlantedCalled.java", """
                class PlantedCalled { void a() throws Exception { for (int i = 0; i < 3; i++) { b(); } }
                  void b() throws Exception { java.util.concurrent.TimeUnit.SECONDS.sleep(1); } }""");
        source("PlantedReference.java", "class PlantedReference { Sleeper s = Thread::sleep; }");
        source("PlantedLambda.java", "class PlantedLambda { Sleeper s = d -> Thread.sleep(d); }");
        source("PlantedImported.java", """
                import static java.util.concurrent.TimeUnit.SECONDS;
                class PlantedImported { void a() throws Exception { while (true) { SECONDS.sleep(1); } } }""");
        source("PlantedWildcard.java", """
                import static java.util.concurrent.TimeUnit.*;
                class PlantedWildcard { void a() throws Exception { while (true) { MILLISECONDS.sleep(1); } } }""");
        source("Clean.java", """
                class Clean { void delay(java.time.Duration d) throws Exception { if (!d.isZero()) { Thread.sleep(d); } }
                  void other() { for (;;) { poller.sleep(1); } } }""");

        assertThat(keys(PrincipleRules.handMadeWaits(sources))).containsExactlyInAnyOrder("PlantedLoop.java",
                "PlantedCalled.java", "PlantedReference.java", "PlantedLambda.java", "PlantedImported.java",
                "PlantedWildcard.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1268")
    @Test
    @DisplayName("ARC-PRN-07 the allow list: a finding with an entry is allowed, an entry without a reason and an entry that nothing uses are problems")
    void allowList() {
        List<Finding> findings = List.of(new Finding("A.a", "found a"), new Finding("B.b", "found b"));

        assertThat(PrincipleRules.problems("ARC-PRN-02", findings, Map.of("A.a", "a reason", "B.b", "another reason")))
                .isEmpty();
        assertThat(PrincipleRules.problems("ARC-PRN-02", findings, Map.of("A.a", "a reason")))
                .singleElement().asString().contains("B.b").contains("found b");
        assertThat(PrincipleRules.problems("ARC-PRN-02", findings, Map.of("A.a", " ", "B.b", "another reason")))
                .singleElement().asString().contains("A.a").contains("no reason");
        assertThat(PrincipleRules.problems("ARC-PRN-02", findings,
                Map.of("A.a", "a reason", "B.b", "another reason", "C.c", "a reason")))
                .singleElement().asString().contains("C.c").contains("remove the entry");
    }
}
