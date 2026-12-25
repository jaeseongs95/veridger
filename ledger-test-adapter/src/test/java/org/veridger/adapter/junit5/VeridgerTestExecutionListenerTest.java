// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.abort;

import java.io.IOException;
import java.io.Serial;
import java.io.UncheckedIOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContextProvider;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.adapter.junit5.VeridgerTestExecutionListener.Config;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.testing.Waits;
import tools.jackson.databind.JsonNode;

@VeridgerKind("UNIT")
class VeridgerTestExecutionListenerTest {

    /** The test task runs classes in parallel; a nested launch runs its fixture classes one after another (a shared clock). */
    private static final String PARALLEL_ENABLED = "junit.jupiter.execution.parallel.enabled";

    private static final String SOME_TEXT = "some text";

    /** How often a fixture ran in the thread of a test, which sets it to zero first. */
    private static final ThreadLocal<AtomicInteger> TRIES = ThreadLocal.withInitial(AtomicInteger::new);

    /** The fixtures that passed in the thread of a test, which clears it first. */
    private static final ThreadLocal<Set<String>> PASSED = ThreadLocal.withInitial(HashSet::new);

    @TempDir
    Path tmp;

    private static int nextTry() {
        return TRIES.get().incrementAndGet();
    }

    /** A value that cannot be read. */
    private static String broken(RuntimeException failure) {
        throw failure;
    }

    @Tag("veridger-fixture")
    static class OutcomesTestCase {

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0101")
        void passes() {
            assertThat(SOME_TEXT).isNotEmpty();
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0102")
        void fails() {
            fail("expected 2 but got 1 for ACME-I-0042\nsecond line");
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0103")
        void breaks() {
            assertThat(broken(new IllegalStateException("broken state"))).isNull();
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0104")
        void breaksWithoutMessage() {
            assertThat(broken(new UnsupportedOperationException())).isNull();
        }

        @Test
        @Disabled("disabled in source")
        @VeridgerCase("SHOP-TC-UNIT-0105")
        void isDisabled() {
            fail("must not run");
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0106")
        void isAborted() {
            String value = abort("no local db");
            assertThat(value).isNull();
        }

        @Test
        @VeridgerCase({ "SHOP-TC-UNIT-0107", "SHOP-TC-UNIT-0108" })
        void checksTwoCases() {
            fail("both");
        }

        @Test
        void hasNoNumber() {
            assertThat(SOME_TEXT).isNotEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7369")
    @Test
    @DisplayName("Each number of a test gets its result, and a test without a number stands in the manifest alone")
    void outcomes() throws IOException {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");
        AtomicLong clock = new AtomicLong();
        run(new VeridgerTestExecutionListener(new Config(manifest.toString(), results.toString(), RepoRoot.path(), null, null,
                "ubuntu", null, null, List.of(RepoRoot.TEST_SOURCES)), () -> clock.addAndGet(5_000_000L)), OutcomesTestCase.class);

        assertThat(ManifestFiles.header(manifest)).satisfies(header -> {
            assertThat(header.tool()).isEqualTo(VeridgerTestExecutionListener.DEFAULT_TOOL_NAME);
            assertThat(header.toolVersion()).isEqualTo(ManifestFormat.DEFAULT_TOOL_VERSION);
            assertThat(header.suite()).as("the suite is the framework when none is set").isEqualTo("junit5");
            assertThat(header.variant()).isEqualTo("ubuntu");
        });
        Map<String, TestLine> tests = ManifestFiles.tests(manifest);
        assertThat(tests).hasSize(8);
        assertThat(tests.get(OutcomesTestCase.class.getName() + ".checksTwoCases()")).satisfies(test -> {
            assertThat(test.caseKind()).isEqualTo("UNIT");
            assertThat(test.caseIds()).containsExactly("SHOP-TC-UNIT-0107", "SHOP-TC-UNIT-0108");
            assertThat(test.framework()).isEqualTo("junit5");
            assertThat(test.path()).isEqualTo(RepoRoot.TEST_SOURCES + "/org/veridger/adapter/junit5/VeridgerTestExecutionListenerTest.java");
            assertThat(test.disabled()).isFalse();
        });
        assertThat(tests.get(OutcomesTestCase.class.getName() + ".hasNoNumber()").caseIds()).isEmpty();
        assertThat(tests.values()).filteredOn(TestLine::disabled).extracting(TestLine::name)
                .containsExactly(OutcomesTestCase.class.getName() + ".isDisabled()");

        Map<String, TestCaseResult> byCase = ManifestFiles.results(results);
        assertThat(byCase).as("a test that the source switches off stands in the manifest alone").hasSize(7)
                .doesNotContainKey("SHOP-TC-UNIT-0105");
        assertThat(byCase.get("SHOP-TC-UNIT-0101")).satisfies(result -> {
            assertResult(result, TestOutcome.PASS, null);
            assertThat(result.durationMs()).isEqualTo(5L);
            assertThat(result.attempts()).isEqualTo(1);
            assertThat(result.parts()).singleElement().satisfies(part -> {
                assertThat(part.name()).isNull();
                assertThat(part.variant()).isEqualTo("ubuntu");
            });
        });
        assertResult(byCase.get("SHOP-TC-UNIT-0102"), TestOutcome.FAIL, "expected 2 but got 1 for [id]");
        assertResult(byCase.get("SHOP-TC-UNIT-0103"), TestOutcome.ERROR, "broken state");
        assertResult(byCase.get("SHOP-TC-UNIT-0104"), TestOutcome.ERROR, "UnsupportedOperationException");
        assertThat(byCase.get("SHOP-TC-UNIT-0106").outcome()).isEqualTo(TestOutcome.SKIP);
        assertThat(byCase.get("SHOP-TC-UNIT-0106").message()).contains("no local db");
        assertResult(byCase.get("SHOP-TC-UNIT-0107"), TestOutcome.FAIL, "both");
        assertResult(byCase.get("SHOP-TC-UNIT-0108"), TestOutcome.FAIL, "both");
        assertThat(Files.readString(manifest) + Files.readString(results)).doesNotContain("ACME-I-0042",
                "second line");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7370")
    @Test
    @DisplayName("The tests that the vectors switch off have no line in the results, and those that are skipped while they run have one")
    void switchedOff() throws IOException {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");
        run(listener(manifest, results), OutcomesTestCase.class);
        Map<String, TestLine> tests = ManifestFiles.tests(manifest);
        Map<String, TestCaseResult> byCase = ManifestFiles.results(results);

        for (JsonNode vector : ContractVectors.of("switchedOff").required("tests")) {
            boolean disabled = vector.required("disabled").asBoolean();
            TestLine test = tests.get(OutcomesTestCase.class.getName() + (disabled ? ".isDisabled()" : ".isAborted()"));
            assertThat(test.disabled()).as(vector.required("name").asString()).isEqualTo(disabled);
            if (vector.required("resultLine").asBoolean()) {
                assertThat(byCase.get(test.caseIds().getFirst()).outcome().name()).isEqualTo(vector.required("outcome").asString());
            } else {
                assertThat(byCase).doesNotContainKeys(test.caseIds().toArray(String[]::new));
            }
        }
    }

    @Tag("veridger-fixture")
    static class PartsTestCase {

        @ParameterizedTest(name = "qty={0}")
        @ValueSource(ints = { 1, 2, 3 })
        @VeridgerCase("SHOP-TC-UNIT-0111")
        void oneRowFails(int qty) {
            assertThat(qty).as("qty").isNotEqualTo(2);
        }

        @RepeatedTest(2)
        @VeridgerCase("SHOP-TC-UNIT-0112")
        void isRepeated() {
            assertThat(SOME_TEXT).isNotEmpty();
        }

        @TestFactory
        @VeridgerCase("SHOP-TC-UNIT-0113")
        Stream<DynamicNode> makesTests() {
            // the place a dynamic test names is not the method that carries the number
            return Stream.of(DynamicTest.dynamicTest("first", URI.create("method:java.lang.String#trim"), () -> { }),
                    DynamicContainer.dynamicContainer("group", Stream.of(DynamicTest.dynamicTest("second", () -> fail("no")))));
        }

        @ParameterizedTest(name = "same name")
        @ValueSource(ints = { 1, 2 })
        @VeridgerCase("SHOP-TC-UNIT-0114")
        void rowsOfOneName(int row) {
            assertThat(row).as("row").isNotEqualTo(1);
        }

        @ParameterizedTest
        @Disabled("rows disabled")
        @ValueSource(ints = { 1, 2 })
        @VeridgerCase("SHOP-TC-UNIT-0115")
        void rowsNeverRun(int row) {
            fail("must not run: " + row);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7371")
    @Test
    @DisplayName("The rows, the repetitions and the dynamic tests of a method are the parts of its result; a row that passes hides none that fails")
    void parts() throws IOException {
        Map<String, TestCaseResult> byCase = resultsOf(1, PartsTestCase.class);

        assertThat(byCase).containsOnlyKeys("SHOP-TC-UNIT-0111", "SHOP-TC-UNIT-0112", "SHOP-TC-UNIT-0113", "SHOP-TC-UNIT-0114");
        assertThat(byCase.get("SHOP-TC-UNIT-0111")).satisfies(result -> {
            assertThat(result.outcome()).isEqualTo(TestOutcome.FAIL);
            assertThat(result.flaky()).isFalse();
            assertThat(result.attempts()).isEqualTo(3);
            assertThat(result.message()).contains("[qty]");
            assertThat(partsOf(result)).containsExactly("qty=2 FAIL", "qty=1 PASS", "qty=3 PASS");
        });
        assertThat(partsOf(byCase.get("SHOP-TC-UNIT-0112"))).hasSize(2).allMatch(part -> part.endsWith(" PASS"));
        assertThat(partsOf(byCase.get("SHOP-TC-UNIT-0113"))).containsExactly("group > second FAIL", "first PASS");
        assertThat(byCase.get("SHOP-TC-UNIT-0114")).as("two rows of one name are one part, not a retry").satisfies(result -> {
            assertThat(result.outcome()).isEqualTo(TestOutcome.FAIL);
            assertThat(result.partCount()).isEqualTo(1);
            assertThat(result.attempts()).isEqualTo(2);
        });
    }

    abstract static class StoreContractCases {

        abstract boolean isBroken();

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0121")
        void roundTrips() {
            assertThat(isBroken()).as("broken").isFalse();
        }

        @Nested
        class WhenEmpty {
            @Test
            @VeridgerCase("SHOP-TC-UNIT-0122")
            void isEmpty() {
                assertThat(isBroken()).as("broken").isFalse();
            }
        }
    }

    @Tag("veridger-fixture")
    static class DiskStoreTestCase extends StoreContractCases {
        @Override
        boolean isBroken() {
            return true;
        }
    }

    @Tag("veridger-fixture")
    static class MemoryStoreTestCase extends StoreContractCases {
        @Override
        boolean isBroken() {
            return false;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7372")
    @Test
    @DisplayName("A method that two classes inherit is one test named by the class that declares it, and each class is a part of its result")
    void inheritedTests() throws IOException {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");
        run(listener(manifest, results), DiskStoreTestCase.class, MemoryStoreTestCase.class);

        assertThat(ManifestFiles.tests(manifest).keySet()).containsExactlyInAnyOrder(
                StoreContractCases.class.getName() + ".roundTrips()", StoreContractCases.WhenEmpty.class.getName() + ".isEmpty()");
        Map<String, TestCaseResult> byCase = ManifestFiles.results(results);
        for (String caseId : List.of("SHOP-TC-UNIT-0121", "SHOP-TC-UNIT-0122")) {
            String method = "SHOP-TC-UNIT-0121".equals(caseId) ? "roundTrips()" : "isEmpty()";
            assertThat(partsOf(byCase.get(caseId))).as(caseId).containsExactlyInAnyOrder(
                    DiskStoreTestCase.class.getName() + " > " + method + " FAIL",
                    MemoryStoreTestCase.class.getName() + " > " + method + " PASS");
        }
    }

    @Tag("veridger-fixture")
    static class BrokenSetUpTestCase {
        @BeforeAll
        static void failSetUp() {
            throw new IllegalStateException("set-up exploded");
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0131")
        void neverRuns() {
            fail("must not run");
        }

        @ParameterizedTest
        @ValueSource(ints = { 1, 2 })
        @VeridgerCase("SHOP-TC-UNIT-0132")
        void rowsNeverCome(int row) {
            fail("must not run: " + row);
        }

        @TestFactory
        @VeridgerCase("SHOP-TC-UNIT-0133")
        Stream<DynamicTest> testsNeverCome() {
            return Stream.of(DynamicTest.dynamicTest("one", () -> fail("must not run")));
        }
    }

    @Tag("veridger-fixture")
    static class AbortedSetUpTestCase {
        @BeforeAll
        static void abortSetUp() {
            abort("no environment");
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0134")
        void isSkipped() {
            fail("must not run");
        }
    }

    @Tag("veridger-fixture")
    static class BrokenTearDownTestCase {
        @Test
        @VeridgerCase("SHOP-TC-UNIT-0135")
        void passes() {
            assertThat(SOME_TEXT).isNotEmpty();
        }

        @Test
        @Disabled("disabled in source")
        @VeridgerCase("SHOP-TC-UNIT-0136")
        void isDisabled() {
            fail("must not run");
        }

        @AfterAll
        static void failTearDown() {
            throw new IllegalStateException("tear-down exploded");
        }
    }

    /** Dynamic tests whose source fails after the first of them, in the factory and in a container of it. */
    @Tag("veridger-fixture")
    static class BrokenSourceTestCase {
        @TestFactory
        @VeridgerCase("SHOP-TC-UNIT-0137")
        Stream<DynamicTest> sourceBreaks() {
            return breaksAfterOne();
        }

        @TestFactory
        @VeridgerCase("SHOP-TC-UNIT-0138")
        Stream<DynamicNode> containerBreaks() {
            return Stream.of(DynamicTest.dynamicTest("before", () -> { }),
                    DynamicContainer.dynamicContainer("broken", breaksAfterOne()));
        }

        private static Stream<DynamicTest> breaksAfterOne() {
            return Stream.of(1, 2).map(i -> {
                if (i == 2) {
                    throw new IllegalStateException("source exploded");
                }
                return DynamicTest.dynamicTest("passes", () -> { });
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7373")
    @Test
    @DisplayName("A failure around the tests is an error of every test it reaches, also of one that never ran, but not of a disabled one")
    void failuresAroundTheTests() throws IOException {
        Map<String, TestCaseResult> byCase = resultsOf(1, BrokenSetUpTestCase.class, AbortedSetUpTestCase.class,
                BrokenTearDownTestCase.class, BrokenSourceTestCase.class);

        for (String neverRan : List.of("SHOP-TC-UNIT-0131", "SHOP-TC-UNIT-0132", "SHOP-TC-UNIT-0133")) {
            assertResult(byCase.get(neverRan), TestOutcome.ERROR, "set-up exploded");
            assertThat(byCase.get(neverRan).partCount()).isEqualTo(1);
            assertThat(byCase.get(neverRan).attempts()).isEqualTo(1);
        }
        assertThat(byCase.get("SHOP-TC-UNIT-0134").outcome()).isEqualTo(TestOutcome.SKIP);
        assertThat(byCase.get("SHOP-TC-UNIT-0134").message()).contains("no environment");
        assertResult(byCase.get("SHOP-TC-UNIT-0135"), TestOutcome.ERROR, "tear-down exploded");
        assertThat(partsOf(byCase.get("SHOP-TC-UNIT-0135"))).containsExactly("(outside the test) ERROR", "passes() PASS");
        assertThat(byCase.get("SHOP-TC-UNIT-0135").attempts()).as("a tear-down is no try of the test").isEqualTo(1);
        assertThat(byCase).doesNotContainKey("SHOP-TC-UNIT-0136");
        assertResult(byCase.get("SHOP-TC-UNIT-0137"), TestOutcome.ERROR, "source exploded");
        assertResult(byCase.get("SHOP-TC-UNIT-0138"), TestOutcome.ERROR, "source exploded");
    }

    @Tag("veridger-fixture")
    static class FlakyTestCase {
        @Test
        @VeridgerCase("SHOP-TC-UNIT-0141")
        void passesOnRetry() {
            if (nextTry() == 1) {
                fail("transient failure");
            }
        }
    }

    /** The tear-down fails in the first plan of a thread and succeeds in the next one. */
    @Tag("veridger-fixture")
    static class FlakyTearDownTestCase {
        @Test
        @VeridgerCase("SHOP-TC-UNIT-0142")
        void passes() {
            assertThat(SOME_TEXT).isNotEmpty();
        }

        @AfterAll
        static void tearDown() {
            if (nextTry() == 1) {
                throw new IllegalStateException("tear-down exploded once");
            }
        }
    }

    abstract static class SharedTestCase {
        @Test
        @VeridgerCase("SHOP-TC-UNIT-0147")
        void isShared() {
            assertThat(SOME_TEXT).isNotEmpty();
        }
    }

    /** The set-up fails in the first plan of a thread and succeeds in the next ones; so does one test in the second plan. */
    @Tag("veridger-fixture")
    static class FlakySetUpTestCase extends SharedTestCase {
        @BeforeAll
        static void setUp() {
            if (nextTry() == 1) {
                throw new IllegalStateException("set-up exploded once");
            }
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0145")
        void first() {
            assertThat(SOME_TEXT).isNotEmpty();
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0146")
        void second() {
            assertThat(SOME_TEXT).isNotEmpty();
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0148")
        void failsInTheSecondPlan() {
            assertThat(TRIES.get()).as("the plan").doesNotHaveValue(2);
        }
    }

    @Tag("veridger-fixture")
    static class SteadySetUpTestCase extends SharedTestCase {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7374")
    @Test
    @DisplayName("A set-up that succeeds in a later plan clears its failure only for the tests that ran in it and passed")
    void aLaterPlanClearsOnlyWhatRanAndPassed() throws IOException {
        TRIES.get().set(0);
        Path results = tmp.resolve("results.ndjson");
        VeridgerTestExecutionListener listener = listener(null, results);
        run(listener, FlakySetUpTestCase.class);

        LauncherFactory.create().execute(request(DiscoverySelectors.selectMethod(FlakySetUpTestCase.class, "second"),
                DiscoverySelectors.selectMethod(FlakySetUpTestCase.class, "failsInTheSecondPlan"),
                DiscoverySelectors.selectClass(SteadySetUpTestCase.class)), listener);

        Map<String, TestCaseResult> byCase = ManifestFiles.results(results);
        assertResult(byCase.get("SHOP-TC-UNIT-0145"), TestOutcome.ERROR, "set-up exploded once");
        assertThat(byCase.get("SHOP-TC-UNIT-0146").outcome()).isEqualTo(TestOutcome.PASS);
        assertThat(byCase.get("SHOP-TC-UNIT-0146").flaky()).isTrue();
        assertThat(partsOf(byCase.get("SHOP-TC-UNIT-0147"))).as("the test passed in another class alone").containsExactlyInAnyOrder(
                "(outside the test) ERROR", SteadySetUpTestCase.class.getName() + " > isShared() PASS");
        assertThat(partsOf(byCase.get("SHOP-TC-UNIT-0148"))).containsExactlyInAnyOrder("(outside the test) ERROR",
                "failsInTheSecondPlan() FAIL");

        run(listener, FlakySetUpTestCase.class);

        assertThat(ManifestFiles.results(results)).hasSize(4).allSatisfy((caseId, result) -> {
            assertThat(result.outcome()).as(caseId).isEqualTo(TestOutcome.PASS);
            assertThat(result.flaky()).as(caseId).isTrue();
        });
    }

    /** Runs the template it extends twice. */
    static final class TwoInvocations implements TestTemplateInvocationContextProvider {
        @Override
        public boolean supportsTestTemplate(ExtensionContext context) {
            return true;
        }

        @Override
        public Stream<TestTemplateInvocationContext> provideTestTemplateInvocationContexts(ExtensionContext context) {
            return Stream.of("first", "second").map(name -> new TestTemplateInvocationContext() {
                @Override
                public String getDisplayName(int invocationIndex) {
                    return name;
                }
            });
        }
    }

    /** The adapter knows a retry template by the simple name of its annotation. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @TestTemplate
    @ExtendWith(TwoInvocations.class)
    @interface RetryingTest {
    }

    @Tag("veridger-fixture")
    static class RetryTemplateTestCase {
        @RetryingTest
        @VeridgerCase("SHOP-TC-UNIT-0143")
        void passesOnRetry() {
            assertThat(nextTry()).as("number of the try").isGreaterThan(1);
        }

        @RetryingTest
        @VeridgerCase("SHOP-TC-UNIT-0149")
        void failsAfterAPass() {
            boolean firstTry = PASSED.get().add("failsAfterAPass");
            assertThat(firstTry).as("first try").isTrue();
        }

        @RetryingTest
        @VeridgerCase("SHOP-TC-UNIT-0144")
        void failsEveryTime() {
            fail("fails every time");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7375")
    @Test
    @DisplayName("Only a retry of the same run makes a pass flaky: in a later test plan, or as an invocation of a retry template")
    void retries() throws IOException {
        for (Class<?> suite : List.of(FlakyTestCase.class, FlakyTearDownTestCase.class)) {
            TRIES.get().set(0);
            String caseId = suite == FlakyTestCase.class ? "SHOP-TC-UNIT-0141" : "SHOP-TC-UNIT-0142";
            assertThat(resultsOf(2, suite).get(caseId)).as(caseId).satisfies(result -> {
                assertThat(result.outcome()).isEqualTo(TestOutcome.PASS);
                assertThat(result.flaky()).isTrue();
                assertThat(result.attempts()).isEqualTo(2);
                assertThat(result.message()).containsAnyOf("transient failure", "tear-down exploded once");
            });
        }

        TRIES.get().set(0);
        PASSED.get().clear();
        Map<String, TestCaseResult> byCase = resultsOf(1, RetryTemplateTestCase.class);
        assertThat(byCase.get("SHOP-TC-UNIT-0149")).as("a pass hides no failure that comes after it").satisfies(result -> {
            assertThat(result.outcome()).isEqualTo(TestOutcome.FAIL);
            assertThat(result.flaky()).isFalse();
            assertThat(result.attempts()).isEqualTo(2);
            assertThat(result.message()).contains("first try");
        });
        assertThat(byCase.get("SHOP-TC-UNIT-0143")).satisfies(result -> {
            assertThat(result.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(result.flaky()).isTrue();
            assertThat(result.partCount()).isEqualTo(1);
        });
        assertResult(byCase.get("SHOP-TC-UNIT-0144"), TestOutcome.FAIL, "fails every time");
        assertThat(byCase.get("SHOP-TC-UNIT-0144").attempts()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7376")
    @Test
    @DisplayName("A listener without a fixed configuration reads its settings at each test plan, starts afresh for other files and is dormant without one")
    void settings() throws IOException {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path first = tmp.resolve("first.ndjson");
        Path second = tmp.resolve("second.ndjson");
        Path source = tmp.resolve("custom-src/" + VeridgerTestExecutionListenerTest.class.getName().replace('.', '/') + ".java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "// the source of the suites\n", StandardCharsets.UTF_8);
        Map<String, String> settings = new HashMap<>(Map.of(
                VeridgerTestExecutionListener.PROP_MANIFEST_OUT, manifest.toString(),
                VeridgerTestExecutionListener.PROP_RESULTS_OUT, first.toString(),
                VeridgerTestExecutionListener.PROP_PROJECT_ROOT, tmp.toString(),
                VeridgerTestExecutionListener.PROP_SUITE, "backend",
                VeridgerTestExecutionListener.PROP_TOOL_NAME, "custom-tool",
                // an environment variable stands in for a property that is not set
                VeridgerTestExecutionListener.ENV_VARIANT, "windows",
                VeridgerTestExecutionListener.ENV_SOURCE_ROOTS, "custom-src"));
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener(
                null, (property, variable) -> settings.containsKey(property) ? settings.get(property) : settings.get(variable),
                () -> 0L, ManifestFormat.MAX_TESTS, new AtomicReference<>());

        run(listener, OutcomesTestCase.class);

        assertThat(ManifestFiles.header(manifest)).satisfies(header -> {
            assertThat(header.tool()).isEqualTo("custom-tool");
            assertThat(header.suite()).isEqualTo("backend");
            assertThat(header.variant()).isEqualTo("windows");
        });
        assertThat(ManifestFiles.tests(manifest).values()).extracting(TestLine::path)
                .containsOnly(tmp.relativize(source).toString().replace('\\', '/'));
        assertThat(ManifestFiles.results(first)).hasSize(7);

        settings.remove(VeridgerTestExecutionListener.PROP_MANIFEST_OUT);
        settings.put(VeridgerTestExecutionListener.PROP_RESULTS_OUT, second.toString());
        run(listener, AbortedSetUpTestCase.class);
        assertThat(ManifestFiles.results(second)).containsOnlyKeys("SHOP-TC-UNIT-0134");

        settings.remove(VeridgerTestExecutionListener.PROP_RESULTS_OUT);
        run(listener, OutcomesTestCase.class);
        assertThat(ManifestFiles.results(second)).as("a dormant plan leaves the files of the last one")
                .containsOnlyKeys("SHOP-TC-UNIT-0134");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7377")
    @Test
    @DisplayName("The defaults stand in for blank settings, and an invalid name of a suite or a variant is refused")
    void configuration() {
        Config defaults = new Config(" ", null, null, " ", " ", " ", " ", " ", null);
        assertThat(defaults.manifestOut()).isNull();
        assertThat(new Config(" out.ndjson", null, null, null, null, null, null, null, null).manifestOut())
                .as("a path is not trimmed: the writer refuses it").isEqualTo(" out.ndjson");
        assertThat(defaults.projectRoot()).isAbsolute();
        assertThat(defaults.framework()).isEqualTo("junit5");
        assertThat(defaults.suite()).isEqualTo("junit5");
        assertThat(defaults.variant()).isNull();
        assertThat(defaults.toolName()).isEqualTo(VeridgerTestExecutionListener.DEFAULT_TOOL_NAME);
        assertThat(new Config(null, null, null, "junit4", null, null, null, null, null).suite()).isEqualTo("junit4");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new Config(null, null, null, null, "back end", null, null, null, null));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new Config(null, null, null, null, null, "win/dows", null, null, null));
        assertThatIllegalArgumentException().isThrownBy(
                () -> listener(defaults, ManifestFormat.MAX_TESTS + 1));
        assertThatIllegalArgumentException().isThrownBy(() -> listener(defaults, 0));
    }

    /** A failure whose message is read only when the test lets it: the listener reads it while it records the result. */
    private static final class HeldFailure extends AssertionError {

        @Serial
        private static final long serialVersionUID = 1L;

        private final transient CountDownLatch reading = new CountDownLatch(1);
        private final transient CountDownLatch release = new CountDownLatch(1);

        @Override
        public String getMessage() {
            reading.countDown();
            try {
                assertThat(release.await(30, TimeUnit.SECONDS)).as("released by the test within 30 seconds").isTrue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "held";
        }
    }

    private static TestIdentifier testNamed(TestPlan plan, String name) {
        return plan.getRoots().stream().flatMap(root -> plan.getDescendants(root).stream())
                .filter(id -> id.isTest() && Objects.equals(id.getDisplayName(), name)).findFirst().orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7378")
    @Test
    @DisplayName("A result that comes from another thread while one is recorded waits for it, and both are recorded")
    void aResultWaitsForTheOneBeingRecorded() throws Exception {
        Path results = tmp.resolve("results.ndjson");
        VeridgerTestExecutionListener listener = listener(null, results);
        TestPlan plan = LauncherFactory.create().discover(request(OutcomesTestCase.class));
        TestIdentifier failing = testNamed(plan, "fails()");
        TestIdentifier passing = testNamed(plan, "passes()");
        HeldFailure failure = new HeldFailure();

        listener.testPlanExecutionStarted(plan);
        Thread first = Thread.ofPlatform().daemon()
                .start(() -> listener.executionFinished(failing, TestExecutionResult.failed(failure)));
        try {
            assertThat(failure.reading.await(10, TimeUnit.SECONDS)).isTrue();
            Thread second = Thread.ofPlatform().daemon()
                    .start(() -> listener.executionFinished(passing, TestExecutionResult.successful()));
            Waits.untilOrFail("the second result waits for the first", Duration.ofSeconds(10),
                    () -> second.getState() == Thread.State.BLOCKED);
            failure.release.countDown();
            assertThat(second.join(Duration.ofSeconds(10))).isTrue();
        } finally {
            failure.release.countDown();
        }
        assertThat(first.join(Duration.ofSeconds(10))).isTrue();
        listener.testPlanExecutionFinished(plan);

        Map<String, TestCaseResult> byCase = ManifestFiles.results(results);
        assertThat(byCase).containsOnlyKeys("SHOP-TC-UNIT-0101", "SHOP-TC-UNIT-0102");
        assertResult(byCase.get("SHOP-TC-UNIT-0101"), TestOutcome.PASS, null);
        assertResult(byCase.get("SHOP-TC-UNIT-0102"), TestOutcome.FAIL, "held");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7379")
    @Test
    @DisplayName("When a file cannot be written or there are too many tests, neither file is left, also not one of an earlier run")
    void failuresClearBothFiles() throws IOException {
        Path folder = Files.createDirectory(tmp.resolve("folder"));
        Path manifest = tmp.resolve("manifest.ndjson");
        TestPlan plan = LauncherFactory.create().discover(request(OutcomesTestCase.class));

        VeridgerTestExecutionListener unwritable = listener(manifest, folder);
        unwritable.testPlanExecutionStarted(plan);
        assertThatThrownBy(() -> unwritable.testPlanExecutionFinished(plan)).isInstanceOf(UncheckedIOException.class);
        assertThat(manifest).as("the manifest was written before the results failed").doesNotExist();
        assertThat(folder).isDirectory();

        Path results = ManifestFiles.write(tmp.resolve("results.ndjson"));
        ManifestFiles.write(manifest);
        VeridgerTestExecutionListener full = listener(config(manifest, results), 2);
        assertThatThrownBy(() -> full.testPlanExecutionStarted(plan)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exceeds limit 2");
        assertThatThrownBy(() -> full.testPlanExecutionFinished(plan)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exceeds limit 2");
        assertThat(manifest).doesNotExist();
        assertThat(results).doesNotExist();
    }

    private static List<String> partsOf(TestCaseResult result) {
        return result.parts().stream().map(part -> part.name() + " " + part.outcome()).toList();
    }

    private static void assertResult(TestCaseResult result, TestOutcome outcome, @Nullable String message) {
        assertThat(result.outcome()).isEqualTo(outcome);
        assertThat(result.flaky()).isFalse();
        assertThat(result.message()).isEqualTo(message);
    }

    /** Runs the suites as often as told with one listener and answers the results by the number of the test case. */
    private Map<String, TestCaseResult> resultsOf(int runs, Class<?>... suites) throws IOException {
        Path results = tmp.resolve(suites[0].getSimpleName() + ".ndjson");
        VeridgerTestExecutionListener listener = listener(null, results);
        for (int run = 0; run < runs; run++) {
            run(listener, suites);
        }
        return ManifestFiles.results(results);
    }

    private Config config(@Nullable Path manifest, Path results) {
        return new Config(manifest == null ? null : manifest.toString(), results.toString(), tmp, null, null, null, null, null,
                null);
    }

    private VeridgerTestExecutionListener listener(@Nullable Path manifest, Path results) {
        return new VeridgerTestExecutionListener(config(manifest, results), () -> 0L);
    }

    /** A listener that takes at most {@code maxTests} tests. */
    private static VeridgerTestExecutionListener listener(Config config, int maxTests) {
        return new VeridgerTestExecutionListener(config, VeridgerTestExecutionListener.Settings.SYSTEM, () -> 0L, maxTests,
                new AtomicReference<>());
    }

    private static void run(VeridgerTestExecutionListener listener, Class<?>... suites) {
        LauncherFactory.create().execute(request(suites), listener);
    }

    private static LauncherDiscoveryRequest request(Class<?>... suites) {
        return request(Stream.of(suites).map(DiscoverySelectors::selectClass).toArray(DiscoverySelector[]::new));
    }

    private static LauncherDiscoveryRequest request(DiscoverySelector... selectors) {
        return LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false").selectors(selectors)
                .build();
    }
}
