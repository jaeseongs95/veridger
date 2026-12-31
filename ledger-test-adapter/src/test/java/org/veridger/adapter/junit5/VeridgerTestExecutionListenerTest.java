// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.abort;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.io.Serial;
import java.io.UncheckedIOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.ref.Reference;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContextProvider;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TagFilter;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.adapter.junit5.VeridgerTestExecutionListener.Config;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.testing.Waits;
import tools.jackson.databind.JsonNode;

@VeridgerKind("UNIT")
class VeridgerTestExecutionListenerTest {

    private static final String SOME_TEXT = "some text";

    /** How long the fixture takes whose duration a test looks at. */
    private static final Duration SLOW = Duration.ofMillis(20);

    /** How often a fixture ran in the thread of a test. */
    private static final ThreadLocal<AtomicInteger> TRIES = ThreadLocal.withInitial(AtomicInteger::new);

    /** The fixtures that passed in the thread of a test. */
    private static final ThreadLocal<Set<String>> PASSED = ThreadLocal.withInitial(HashSet::new);

    @TempDir
    Path tmp;

    /** The next test of the thread counts from nothing. */
    @AfterEach
    void forgetWhatRan() {
        TRIES.remove();
        PASSED.remove();
    }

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
        void passes() throws InterruptedException {
            Waits.hang(SLOW);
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
        long before = System.nanoTime();
        ListenerRuns.run(Map.of(VeridgerTestExecutionListener.PROP_MANIFEST_OUT, manifest.toString(),
                VeridgerTestExecutionListener.PROP_RESULTS_OUT, results.toString(),
                VeridgerTestExecutionListener.PROP_PROJECT_ROOT, RepoRoot.path().toString(),
                VeridgerTestExecutionListener.PROP_VARIANT, "ubuntu",
                VeridgerTestExecutionListener.PROP_SOURCE_ROOTS, RepoRoot.TEST_SOURCES), OutcomesTestCase.class);
        long wholeRunMs = Duration.ofNanos(System.nanoTime() - before).toMillis();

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
            assertThat(result.durationMs()).as("milliseconds from the start to the end of the test")
                    .isBetween(SLOW.toMillis() / 2, wholeRunMs);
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
        ListenerRuns.run(ListenerRuns.settings(tmp, manifest, results), OutcomesTestCase.class);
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
        ListenerRuns.run(ListenerRuns.settings(tmp, manifest, results), DiskStoreTestCase.class, MemoryStoreTestCase.class);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7977")
    @Test
    @DisplayName("Classes that inherit a test and run in several JVMs are the parts of its result, as in one JVM; a test with one "
            + "part lists none")
    void inheritedTestsOfSeveralJvms() throws IOException {
        Path alone = tmp.resolve("one-jvm.ndjson");
        ListenerRuns.run(ListenerRuns.settings(tmp, alone), DiskStoreTestCase.class, MemoryStoreTestCase.class,
                AbortedSetUpTestCase.class);
        Path parts = Files.createDirectory(tmp.resolve("parts"));
        for (Class<?> suite : List.of(DiskStoreTestCase.class, MemoryStoreTestCase.class, AbortedSetUpTestCase.class)) {
            // the JVM of this test stands for one JVM after another: each has a folder of its own, whose files then come together
            Path own = Files.createDirectory(tmp.resolve(suite.getSimpleName()));
            Map<String, String> settings = new HashMap<>(ListenerRuns.settings(tmp, tmp.resolve("unused.ndjson")));
            settings.put(VeridgerTestExecutionListener.PROP_PARTS_DIR, own.toString());
            ListenerRuns.run(settings, suite);
            try (Stream<Path> files = Files.list(own)) {
                Path file = files.reduce((_, _) -> fail("one file, and no mark of a JVM that did not finish")).orElseThrow();
                Files.move(file, parts.resolve(suite.getSimpleName() + VeridgerRunParts.RESULTS));
            }
        }
        Path joined = tmp.resolve("several-jvms.ndjson");

        VeridgerRunParts.join(List.of(parts), null, joined, VeridgerTestExecutionListener.DEFAULT_TOOL_NAME);

        assertThat(withoutDurations(joined)).isEqualTo(withoutDurations(alone)).hasSize(4)
                .anyMatch(line -> line.contains("\"part_count\":2"));
        assertThat(tmp.resolve("unused.ndjson")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8449")
    @Test
    @DisplayName("The name of the run stands before the names of the files of a JVM in the parts folder, and a run without one "
            + "names them as before")
    void partFilesNameTheirRun() throws IOException {
        for (String run : List.of("20260102T030405006Z-0a1b2c3d", "")) {
            Path own = Files.createDirectory(tmp.resolve(run.isEmpty() ? "without" : "with"));
            Map<String, String> settings = new HashMap<>(
                    ListenerRuns.settings(tmp, tmp.resolve("unused-manifest.ndjson"), tmp.resolve("unused.ndjson")));
            settings.put(VeridgerTestExecutionListener.PROP_PARTS_DIR, own.toString());
            settings.put(VeridgerTestExecutionListener.PROP_RUN_ID, run);

            ListenerRuns.run(settings, DiskStoreTestCase.class);

            try (Stream<Path> files = Files.list(own)) {
                assertThat(files.map(file -> String.valueOf(file.getFileName())).toList()).hasSize(2)
                        .allMatch(name -> name.startsWith(run.isEmpty() ? "jvm-" : run + "~jvm-"));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8450")
    @Test
    @DisplayName("A dry run writes the manifest that the discovery writes, with the tests that the source switches off, and no result, "
            + "and the results of an earlier run are gone")
    void aDryRunWritesTheListOfTheDiscovery() throws IOException {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = Files.writeString(tmp.resolve("results.ndjson"), "of the run before");
        Path discovered = tmp.resolve("discovered.ndjson");
        Map<String, String> settings = new HashMap<>(ListenerRuns.settings(tmp, manifest, results));
        settings.put("junit.platform.execution.dryRun.enabled", "true");
        Class<?>[] suites = { VeridgerJUnitDiscoveryTest.DiscoverableTestCase.class,
                VeridgerJUnitDiscoveryTest.ParameterizedTestCase.class };

        ListenerRuns.run(settings, suites);
        VeridgerJUnitDiscovery.run(new String[] { "--out=" + discovered, "--root=" + tmp,
                "--select-class=" + suites[0].getName(), "--select-class=" + suites[1].getName() });

        assertThat(ManifestFiles.tests(manifest)).isNotEmpty().isEqualTo(ManifestFiles.tests(discovered));
        assertThat(ManifestFiles.tests(manifest).values()).anyMatch(TestLine::disabled);
        assertThat(results).doesNotExist();
    }

    /** The lines of a file in the order of their texts, but for how long the tests took. */
    private static List<String> withoutDurations(Path file) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .map(line -> line.replaceAll(",\"duration_ms\":[0-9]+", "")).sorted().toList();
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

    /** A parameterized class whose values cannot be made: JUnit then never tells of the tests in it. */
    @Tag("veridger-fixture")
    @ParameterizedClass
    @MethodSource("noRows")
    static class RowlessTestCase {

        @Parameter
        int row;

        static Stream<Integer> noRows() {
            return Stream.of();
        }

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0151")
        void neverRuns() {
            fail("must not run: " + row);
        }

        @Test
        @Tag("slow")
        @VeridgerCase("SHOP-TC-UNIT-0152")
        void isNotChosen() {
            fail("must not run: " + row);
        }

        @Nested
        class Inside {
            @ParameterizedTest
            @ValueSource(ints = { 1, 2 })
            @VeridgerCase("SHOP-TC-UNIT-0153")
            void rowsNeverCome(int inner) {
                fail("must not run: " + inner);
            }
        }
    }

    /** The parameterized classes stand in a class whose set-up fails, or are skipped by a condition. */
    @Tag("veridger-fixture")
    static class UnreachedRowsTestCase {

        @BeforeAll
        static void failSetUp() {
            throw new IllegalStateException("set-up exploded");
        }

        @Nested
        @ParameterizedClass
        @ValueSource(ints = { 1, 2 })
        class Rows {

            @Parameter
            int row;

            @Test
            @VeridgerCase("SHOP-TC-UNIT-0154")
            void neverRuns() {
                fail("must not run: " + row);
            }
        }
    }

    @Tag("veridger-fixture")
    @ParameterizedClass
    @ValueSource(ints = { 1, 2 })
    @EnabledIfSystemProperty(named = "veridger.no.such.property", matches = "x", disabledReason = "no environment")
    static class SkippedRowsTestCase {

        @Parameter
        int row;

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0155")
        void isSkipped() {
            fail("must not run: " + row);
        }
    }

    @Tag("veridger-fixture")
    @ParameterizedClass
    @ValueSource(ints = { 1, 2 })
    static class RowsTestCase {

        @Parameter
        int row;

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0156")
        void ofEveryRow() {
            assertThat(row).isPositive();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8111")
    @Test
    @DisplayName("The tests of a parameterized class have a result and a line in the manifest also when their runs never come: an error when its values or a set-up around it fail, a skip when it is skipped; a test that the filters leave out has none")
    void testsOfAParameterizedClassWithoutRuns() throws IOException {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");

        LauncherFactory.create().execute(ListenerRuns.request(ListenerRuns.settings(tmp, manifest, results),
                TagFilter.excludeTags("slow"), RowlessTestCase.class, UnreachedRowsTestCase.class, SkippedRowsTestCase.class,
                RowsTestCase.class));

        Map<String, TestCaseResult> byCase = ManifestFiles.results(results);
        assertThat(byCase).containsOnlyKeys("SHOP-TC-UNIT-0151", "SHOP-TC-UNIT-0153", "SHOP-TC-UNIT-0154", "SHOP-TC-UNIT-0155",
                "SHOP-TC-UNIT-0156");
        for (String rowless : List.of("SHOP-TC-UNIT-0151", "SHOP-TC-UNIT-0153")) {
            assertThat(byCase.get(rowless)).satisfies(result -> {
                assertThat(result.outcome()).isEqualTo(TestOutcome.ERROR);
                assertThat(result.message()).contains("at least one");
                assertThat(result.attempts()).isEqualTo(1);
            });
        }
        assertResult(byCase.get("SHOP-TC-UNIT-0154"), TestOutcome.ERROR, "set-up exploded");
        assertThat(byCase.get("SHOP-TC-UNIT-0155").outcome()).isEqualTo(TestOutcome.SKIP);
        assertThat(byCase.get("SHOP-TC-UNIT-0155").message()).contains("no environment");
        assertThat(byCase.get("SHOP-TC-UNIT-0156").outcome()).isEqualTo(TestOutcome.PASS);
        assertThat(byCase.get("SHOP-TC-UNIT-0156").parts()).as("one part for each row and none around them").hasSize(2);
        assertThat(ManifestFiles.tests(manifest)).containsOnlyKeys(RowlessTestCase.class.getName() + ".neverRuns()",
                RowlessTestCase.class.getName() + "$Inside.rowsNeverCome(int)",
                UnreachedRowsTestCase.class.getName() + "$Rows.neverRuns()", SkippedRowsTestCase.class.getName() + ".isSkipped()",
                RowsTestCase.class.getName() + ".ofEveryRow()");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8112")
    @Test
    @DisplayName("A chosen test of a parameterized class that is not chosen itself has a result also when an earlier discovery of the same class is still in use")
    void aChosenTestOfAClassThatWasFoundBefore() throws IOException {
        Path results = tmp.resolve("results.ndjson");
        LauncherDiscoveryRequest onlySlow = ListenerRuns.request(ListenerRuns.settings(tmp, results), TagFilter.includeTags("slow"),
                RowlessTestCase.class);
        TestPlan earlier = LauncherFactory.create().discover(onlySlow);

        LauncherFactory.create().execute(onlySlow);

        Map<String, TestCaseResult> byCase = ManifestFiles.results(results);
        assertThat(byCase).containsOnlyKeys("SHOP-TC-UNIT-0152");
        assertThat(byCase.get("SHOP-TC-UNIT-0152").outcome()).isEqualTo(TestOutcome.ERROR);
        Reference.reachabilityFence(earlier);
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
        Path results = tmp.resolve("results.ndjson");
        Map<String, String> settings = ListenerRuns.settings(tmp, results);
        ListenerRuns.run(settings, FlakySetUpTestCase.class);

        LauncherFactory.create().execute(ListenerRuns.request(settings,
                DiscoverySelectors.selectMethod(FlakySetUpTestCase.class, "second"),
                DiscoverySelectors.selectMethod(FlakySetUpTestCase.class, "failsInTheSecondPlan"),
                DiscoverySelectors.selectClass(SteadySetUpTestCase.class)));

        Map<String, TestCaseResult> byCase = ManifestFiles.results(results);
        assertResult(byCase.get("SHOP-TC-UNIT-0145"), TestOutcome.ERROR, "set-up exploded once");
        assertThat(byCase.get("SHOP-TC-UNIT-0146").outcome()).isEqualTo(TestOutcome.PASS);
        assertThat(byCase.get("SHOP-TC-UNIT-0146").flaky()).isTrue();
        assertThat(partsOf(byCase.get("SHOP-TC-UNIT-0147"))).as("the test passed in another class alone").containsExactlyInAnyOrder(
                "(outside the test) ERROR", SteadySetUpTestCase.class.getName() + " > isShared() PASS");
        assertThat(partsOf(byCase.get("SHOP-TC-UNIT-0148"))).containsExactlyInAnyOrder("(outside the test) ERROR",
                "failsInTheSecondPlan() FAIL");

        ListenerRuns.run(settings, FlakySetUpTestCase.class);

        assertThat(ManifestFiles.results(results)).hasSize(4).allSatisfy((caseId, result) -> {
            assertThat(result.outcome()).as(caseId).isEqualTo(TestOutcome.PASS);
            assertThat(result.flaky()).as(caseId).isTrue();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8113")
    @Test
    @DisplayName("A run of other files in between ends the retries: the same files written again begin with nothing of their earlier run")
    void aRunOfOtherFilesEndsTheRetries() throws IOException {
        Path results = tmp.resolve("results.ndjson");
        Map<String, String> settings = ListenerRuns.settings(tmp, results);
        ListenerRuns.run(settings, FlakyTestCase.class);
        assertThat(ManifestFiles.results(results).get("SHOP-TC-UNIT-0141").outcome()).isEqualTo(TestOutcome.FAIL);

        resultsOf(1, AbortedSetUpTestCase.class);
        ListenerRuns.run(settings, FlakyTestCase.class);

        TestCaseResult again = ManifestFiles.results(results).get("SHOP-TC-UNIT-0141");
        assertResult(again, TestOutcome.PASS, null);
        assertThat(again.attempts()).isEqualTo(1);
    }

    /** The tear-down fails in the first plan of a thread; in the next one a row of a method fails and one of another is aborted. */
    @Tag("veridger-fixture")
    static class RowsOfARerunTestCase {
        @ParameterizedTest(name = "row {0}")
        @ValueSource(ints = { 1, 2 })
        @VeridgerCase("SHOP-TC-UNIT-0161")
        void oneRowFails(int row) {
            assertThat(row == 2 && TRIES.get().get() > 0).as("the second row in the second plan").isFalse();
        }

        @ParameterizedTest(name = "row {0}")
        @ValueSource(ints = { 1, 2 })
        @VeridgerCase("SHOP-TC-UNIT-0162")
        void oneRowIsAborted(int row) {
            assumeFalse(row == 2 && TRIES.get().get() > 0, "no environment for the second row");
            assertThat(row).as("a row that has an environment in this plan").isBetween(1, TRIES.get().get() == 0 ? 2 : 1);
        }

        @AfterAll
        static void tearDown() {
            if (nextTry() == 1) {
                throw new IllegalStateException("tear-down exploded once");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8363")
    @Test
    @DisplayName("A rerun takes back the failure around the rows of a method only when no row fails in it; an aborted row is no "
            + "failure")
    void aRerunWithARowThatFailsKeepsTheFailureAround() throws IOException {
        TRIES.get().set(0);

        Map<String, TestCaseResult> byCase = resultsOf(2, RowsOfARerunTestCase.class);

        assertThat(partsOf(byCase.get("SHOP-TC-UNIT-0161"))).contains("(outside the test) ERROR", "row 2 FAIL");
        assertThat(byCase.get("SHOP-TC-UNIT-0161").flaky()).isFalse();
        assertThat(partsOf(byCase.get("SHOP-TC-UNIT-0162"))).contains("(outside the test) PASS", "row 1 PASS");
        assertThat(byCase.get("SHOP-TC-UNIT-0162").outcome()).isEqualTo(TestOutcome.PASS);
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8364")
    @Test
    @DisplayName("Whether a run passed is told by its try that finished last, also when the tries finish in another order than the "
            + "plan lists them")
    void theTryThatFinishedLastTellsWhetherARunPassed() throws IOException {
        Path results = tmp.resolve("results.ndjson");
        AtomicReference<@Nullable TestPlan> captured = new AtomicReference<>();
        PASSED.get().clear();
        // a run without the listener of the adapter, so that the plan holds the invocations and nothing is recorded yet
        LauncherFactory.create(LauncherConfig.builder().enableTestExecutionListenerAutoRegistration(false).build())
                .execute(ListenerRuns.request(ListenerRuns.settings(tmp, results), RetryTemplateTestCase.class),
                        new TestExecutionListener() {
                            @Override
                            public void testPlanExecutionStarted(TestPlan testPlan) {
                                captured.set(testPlan);
                            }
                        });
        TestPlan plan = Objects.requireNonNull(captured.get());
        TestIdentifier method = failsEveryTime(plan);
        List<TestIdentifier> tries = List.copyOf(plan.getChildren(method));
        TestIdentifier suite = plan.getParent(method).orElseThrow();
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener();

        listener.testPlanExecutionStarted(plan);
        listener.executionFinished(suite, TestExecutionResult.failed(new IllegalStateException("set-up exploded")));
        listener.testPlanExecutionFinished(plan);
        listener.testPlanExecutionStarted(plan);
        listener.executionFinished(tries.getLast(), TestExecutionResult.failed(new AssertionError("the first to finish")));
        listener.executionFinished(tries.getFirst(), TestExecutionResult.successful());
        listener.executionFinished(suite, TestExecutionResult.successful());
        listener.testPlanExecutionFinished(plan);

        assertThat(partsOf(ManifestFiles.results(results).get("SHOP-TC-UNIT-0144"))).contains("(outside the test) PASS");
    }

    private static TestIdentifier failsEveryTime(TestPlan plan) {
        return plan.getRoots().stream().flatMap(root -> plan.getDescendants(root).stream())
                .filter(id -> "failsEveryTime()".equals(id.getDisplayName())).findFirst().orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7376")
    @Test
    @DisplayName("The listener reads its settings at each test plan, starts afresh for other files and is dormant without one")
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
                VeridgerTestExecutionListener.PROP_VARIANT, "windows",
                VeridgerTestExecutionListener.PROP_SOURCE_ROOTS, "custom-src"));
        // one launcher keeps its listener for every plan
        Launcher launcher = LauncherFactory.create();

        launcher.execute(ListenerRuns.request(settings, OutcomesTestCase.class));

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
        launcher.execute(ListenerRuns.request(settings, AbortedSetUpTestCase.class));
        assertThat(ManifestFiles.results(second)).containsOnlyKeys("SHOP-TC-UNIT-0134");

        settings.remove(VeridgerTestExecutionListener.PROP_RESULTS_OUT);
        launcher.execute(ListenerRuns.request(settings, OutcomesTestCase.class));
        assertThat(ManifestFiles.results(second)).as("a dormant plan leaves the files of the last one")
                .containsOnlyKeys("SHOP-TC-UNIT-0134");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7377")
    @Test
    @DisplayName("The defaults stand in for blank settings, and an invalid name of a suite or a variant is refused")
    void configuration() {
        Config defaults = config(Map.of());
        assertThat(defaults.projectRoot()).isAbsolute();
        assertThat(defaults.framework()).isEqualTo("junit5");
        assertThat(defaults.suite()).isEqualTo("junit5");
        assertThat(defaults.variant()).isNull();
        assertThat(defaults.toolName()).isEqualTo(VeridgerTestExecutionListener.DEFAULT_TOOL_NAME);
        assertThat(config(Map.of(VeridgerTestExecutionListener.PROP_FRAMEWORK, "junit4")).suite()).isEqualTo("junit4");
        for (Map<String, String> refused : List.of(Map.of(VeridgerTestExecutionListener.PROP_SUITE, "back end"),
                Map.of(VeridgerTestExecutionListener.PROP_VARIANT, "win/dows"))) {
            assertThatIllegalArgumentException().as(refused.toString()).isThrownBy(() -> config(refused));
        }
    }

    private static Config config(Map<String, String> settings) {
        return Config.from(ListenerRuns.request(settings, OutcomesTestCase.class).getConfigurationParameters());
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
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener();
        TestPlan plan = plan(ListenerRuns.settings(tmp, results));
        TestIdentifier failing = testNamed(plan, "fails()");
        TestIdentifier passing = testNamed(plan, "passes()");
        HeldFailure failure = new HeldFailure();

        listener.testPlanExecutionStarted(plan);
        Thread first = Thread.ofPlatform().daemon()
                .start(() -> listener.executionFinished(failing, TestExecutionResult.failed(failure)));
        try {
            assertThat(failure.reading.await(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).isTrue();
            Thread second = Thread.ofPlatform().daemon()
                    .start(() -> listener.executionFinished(passing, TestExecutionResult.successful()));
            Waits.untilOrFail("the second result waits for the first", Waits.STUCK,
                    () -> second.getState() == Thread.State.BLOCKED);
            failure.release.countDown();
            assertThat(second.join(Waits.STUCK)).isTrue();
        } finally {
            failure.release.countDown();
        }
        assertThat(first.join(Waits.STUCK)).isTrue();
        listener.testPlanExecutionFinished(plan);

        Map<String, TestCaseResult> byCase = ManifestFiles.results(results);
        assertThat(byCase).containsOnlyKeys("SHOP-TC-UNIT-0101", "SHOP-TC-UNIT-0102");
        assertResult(byCase.get("SHOP-TC-UNIT-0101"), TestOutcome.PASS, null);
        assertResult(byCase.get("SHOP-TC-UNIT-0102"), TestOutcome.FAIL, "held");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7379")
    @Test
    @DisplayName("When a file cannot be written or a setting is refused, neither file is left, also not one of an earlier run")
    void failuresClearBothFiles() throws IOException {
        Path folder = Files.createDirectory(tmp.resolve("folder"));
        Path manifest = tmp.resolve("manifest.ndjson");

        for (String unwritable : List.of(folder.toString(), folder + "/a path is not trimmed.ndjson ")) {
            Map<String, String> settings = new HashMap<>(ListenerRuns.settings(tmp, manifest, folder));
            settings.put(VeridgerTestExecutionListener.PROP_RESULTS_OUT, unwritable);
            VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener();
            TestPlan plan = plan(settings);
            listener.testPlanExecutionStarted(plan);
            assertThatThrownBy(() -> listener.testPlanExecutionFinished(plan)).isInstanceOf(UncheckedIOException.class);
            assertThat(manifest).as("the manifest was written before the results failed").doesNotExist();
            assertThat(folder).isEmptyDirectory();
        }

        Path results = ManifestFiles.write(tmp.resolve("results.ndjson"));
        ManifestFiles.write(manifest);
        Map<String, String> settings = new HashMap<>(ListenerRuns.settings(tmp, manifest, results));
        settings.put(VeridgerTestExecutionListener.PROP_SUITE, "back end");
        TestPlan plan = plan(settings);
        VeridgerTestExecutionListener refusing = new VeridgerTestExecutionListener();
        assertThatThrownBy(() -> refusing.testPlanExecutionStarted(plan)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("back end");
        assertThatThrownBy(() -> refusing.testPlanExecutionFinished(plan)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("back end");
        assertThat(manifest).doesNotExist();
        assertThat(results).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8838")
    @Test
    @DisplayName("A run whose output another run holds leaves its files as they are and names the path")
    void anOutputThatAnotherRunHoldsIsLeftAlone() throws IOException {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = Files.writeString(tmp.resolve("results.ndjson"), "of the other run");
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener();
        TestPlan plan = plan(ListenerRuns.settings(tmp, manifest, results));

        // the lock that the other run holds, taken here as a process of its own takes it
        try (FileChannel other = FileChannel.open(tmp.resolve("results.ndjson.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE); FileLock _ = other.lock()) {
            assertThatThrownBy(() -> listener.testPlanExecutionStarted(plan)).isInstanceOf(UncheckedIOException.class)
                    .hasMessageContaining(results.toString());
            listener.testPlanExecutionFinished(plan);
            assertThatThrownBy(() -> VeridgerRunParts.join(List.of(tmp), null, results,
                    VeridgerTestExecutionListener.DEFAULT_TOOL_NAME)).isInstanceOf(IOException.class)
                            .hasMessageContaining(results.toString());
        }

        assertThat(results).hasContent("of the other run");
        assertThat(manifest).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8839")
    @Test
    @DisplayName("A run writes its outputs after the run before it has ended, whose lock files are still there")
    void theLockFilesOfAnEndedRunDoNoHarm() throws IOException {
        Path results = tmp.resolve("results.ndjson");
        ListenerRuns.run(ListenerRuns.settings(tmp, results), OutcomesTestCase.class);
        assertThat(tmp.resolve("results.ndjson.lock")).exists();
        Files.writeString(results, "of the run before");

        ListenerRuns.run(ListenerRuns.settings(tmp, results), OutcomesTestCase.class);

        assertThat(ManifestFiles.results(results)).containsKey("SHOP-TC-UNIT-0101");
    }

    /** The plan of the fixture with every outcome, for a listener that the test calls itself. */
    private static TestPlan plan(Map<String, String> settings) {
        return LauncherFactory.create().discover(ListenerRuns.request(settings, OutcomesTestCase.class));
    }

    private static List<String> partsOf(TestCaseResult result) {
        return result.parts().stream().map(part -> part.name() + " " + part.outcome()).toList();
    }

    private static void assertResult(TestCaseResult result, TestOutcome outcome, @Nullable String message) {
        assertThat(result.outcome()).isEqualTo(outcome);
        assertThat(result.flaky()).isFalse();
        assertThat(result.message()).isEqualTo(message);
    }

    /** Runs the suites as often as told, each time with a launcher of its own, and answers the results by the number of the test case. */
    private Map<String, TestCaseResult> resultsOf(int runs, Class<?>... suites) throws IOException {
        Path results = tmp.resolve(suites[0].getSimpleName() + ".ndjson");
        for (int run = 0; run < runs; run++) {
            ListenerRuns.run(ListenerRuns.settings(tmp, results), suites);
        }
        return ManifestFiles.results(results);
    }
}
