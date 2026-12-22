// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.abort;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Collectors;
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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.ConfigurationParameters;
import org.junit.platform.engine.OutputDirectoryCreator;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.application.tests.ingest.TestFileInput;
import org.veridger.application.tests.ingest.TestFileSyntax;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.tests.ingest.TestNdjsonWriter;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.rule.TestOutcome;

class VeridgerTestExecutionListenerTest {

    /** The test task runs classes in parallel; a nested launch runs its fixture classes one after another (a shared clock). */
    private static final String PARALLEL_ENABLED = "junit.jupiter.execution.parallel.enabled";

    private static final String VERSION = ManifestFormat.DEFAULT_TOOL_VERSION;
    private static final String STDOUT_MARKER = "secret-stdout-must-not-appear";
    /** The attempts of {@link FlakyTestCase}; each test that runs it starts its own count, so no two of them share one. */
    private static final ThreadLocal<AtomicInteger> RETRY_COUNTER = ThreadLocal.withInitial(AtomicInteger::new);

    @TempDir
    Path tmp;

    /** Every producer needs the kind map at the project root; these tests use the temporary folder as the root. */
    @org.junit.jupiter.api.BeforeEach
    void writeKindMap() throws java.io.IOException {
        java.nio.file.Files.writeString(tmp.resolve(TestKindMap.FILE_NAME), "** = UNIT\n",
                java.nio.charset.StandardCharsets.UTF_8);
    }

    @Tag("veridger-fixture")
    @Tag("suite-tag")
    static class SampleTestCase {

        @Test
        @Tag("fast")
        @DisplayName("adds item cleanly (ACME-T-0001)")
        void addsItem() {
            System.out.println(STDOUT_MARKER);
            assertThat(STDOUT_MARKER).isNotEmpty();
        }

        @Test
        void failsAssertion() {
            fail("expected 2 but got 1 for ACME-I-0042\nsecond line");
        }

        @Test
        void throwsUnexpectedError() {
            IllegalStateException error = new IllegalStateException("broken state");
            assertThat(error).hasMessage("broken state");
            throw error;
        }

        @Test
        @Disabled("disabled in source")
        void disabledMethod() {
            fail("must not run");
        }

        @Test
        void abortedAtRuntime() {
            String reason = "no local db";
            assertThat(reason).isNotBlank();
            abort(reason);
        }

        @ParameterizedTest
        @ValueSource(ints = { 10, 20 })
        void parameterized(int value) {
            assertThat(value).isPositive();
        }

        @ParameterizedTest
        @Disabled("parameterized disabled")
        @ValueSource(strings = { "a", "b" })
        void disabledParameterized(String value) {
            fail("must not run: " + value);
        }

        @TestFactory
        Stream<DynamicTest> dynamicFactory() {
            return Stream.of(
                    DynamicTest.dynamicTest("first", () -> assertThat("first").hasSize(5)),
                    DynamicTest.dynamicTest("second", () -> assertThat("second").hasSize(6)));
        }

        @Nested
        class NestedGroup {
            @Test
            void insideNested() {
                assertThat(true).isTrue();
            }
        }
    }

    @Tag("veridger-fixture")
    @Disabled("entire class disabled")
    static class DisabledClassTestCase {
        @Test
        void neverRuns() {
            fail("must not run");
        }
    }

    @Tag("veridger-fixture")
    static class FlakyTestCase {
        @Test
        void stabilizesOnSecondAttempt() {
            if (RETRY_COUNTER.get().incrementAndGet() == 1) {
                fail("transient failure ACME-I-0077\ntrace");
            }
        }
    }

    /**
     * Two tests that declare one {@code test_ref}: the first passes, the container of the second fails before it runs.
     * Jupiter runs the methods of a class before its nested classes.
     */
    @Tag("veridger-fixture")
    static class SharedRefTestCase {
        @Test
        @VeridgerCase(testRef = "shared.ref")
        void passesFirst() {
            assertThat(true).isTrue();
        }

        @Nested
        @TestInstance(TestInstance.Lifecycle.PER_CLASS)
        class BrokenSetup {
            @BeforeAll
            void failSetup() {
                throw new IllegalStateException("nested setup exploded");
            }

            @Test
            @VeridgerCase(testRef = "shared.ref")
            void neverRuns() {
                fail("must not run");
            }
        }
    }

    @Tag("veridger-fixture")
    static class BrokenBeforeAllTestCase {
        @BeforeAll
        static void failSetup() {
            throw new IllegalStateException("beforeAll exploded");
        }

        @Test
        void blockedByBeforeAll() {
            assertThat(true).isTrue();
        }
    }

    @Tag("veridger-fixture")
    static class AbortedBeforeAllTestCase {
        @BeforeAll
        static void abortSetup() {
            abort("env skipped");
        }

        @Test
        void skippedByBeforeAll() {
            assertThat(true).isTrue();
        }
    }

    @Tag("veridger-fixture")
    static class NullMessageErrorTestCase {
        @Test
        void throwsWithoutMessage() {
            NullPointerException error = new NullPointerException();
            assertThat(error.getMessage()).isNull();
            throw error;
        }
    }

    @Test
    @DisplayName("The kind of a case is the one of the kind map for its source path; without the map no output is written")
    void theKindComesFromTheKindMapOfTheProjectRoot() throws Exception {
        Path root = Files.createDirectory(tmp.resolve("project"));
        Path source = root.resolve("src/integrationTest/java/" + SampleTestCase.class.getName().replace('.', '/')
                .replaceAll("\\$.*", "") + ".java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "// the source of the suite\n", StandardCharsets.UTF_8);
        Files.writeString(root.resolve(TestKindMap.FILE_NAME), "**/src/integrationTest/** = INT\n", StandardCharsets.UTF_8);
        Path manifestOut = tmp.resolve("kind-manifest.ndjson");
        VeridgerTestExecutionListener.Config config = new VeridgerTestExecutionListener.Config(manifestOut.toString(), null,
                root, "junit5", null, null, List.of("src/integrationTest/java"));
        LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(DiscoverySelectors.selectClass(SampleTestCase.class)).build(),
                new VeridgerTestExecutionListener(config, () -> 0L));
        List<TestRecord> manifest = parseWithVeridger(manifestOut);
        assertThat(manifest.subList(1, manifest.size())).isNotEmpty()
                .allSatisfy(line -> assertThat(((CaseLine) line).caseKind()).isEqualTo("INT"));

        Files.delete(root.resolve(TestKindMap.FILE_NAME));
        Path noMapOut = tmp.resolve("no-map-manifest.ndjson");
        VeridgerTestExecutionListener.Config noMap = new VeridgerTestExecutionListener.Config(noMapOut.toString(), null,
                root, "junit5", null, null, List.of("src/integrationTest/java"));
        LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(DiscoverySelectors.selectClass(SampleTestCase.class)).build(),
                new VeridgerTestExecutionListener(noMap, () -> 0L));
        assertThat(noMapOut).doesNotExist();
    }

    @Test
    @DisplayName("Listener writes manifest and results v2 NDJSON that round-trip cleanly through Veridger TestNdjsonReader")
    void executesSuiteAndCrossParsesWithVeridgerReader() throws Exception {
        Path manifestOut = tmp.resolve("manifest.ndjson");
        Path resultsOut = tmp.resolve("results.ndjson");
        AtomicLong fakeClock = new AtomicLong(1_000_000_000L);
        VeridgerTestExecutionListener.Config config = new VeridgerTestExecutionListener.Config(
                manifestOut.toString(),
                resultsOut.toString(),
                RepoRoot.path(),
                "junit5",
                "veridger-junit5-adapter",
                VERSION,
                List.of(RepoRoot.TEST_SOURCES));
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener(config,
                () -> fakeClock.addAndGet(5_000_000L));

        LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(
                        DiscoverySelectors.selectClass(SampleTestCase.class),
                        DiscoverySelectors.selectClass(DisabledClassTestCase.class),
                        DiscoverySelectors.selectClass(BrokenBeforeAllTestCase.class),
                        DiscoverySelectors.selectClass(AbortedBeforeAllTestCase.class),
                        DiscoverySelectors.selectClass(NullMessageErrorTestCase.class))
                .build();
        Launcher launcher = LauncherFactory.create();
        launcher.execute(request, listener);

        String manifestText = Files.readString(manifestOut, StandardCharsets.UTF_8);
        String resultsText = Files.readString(resultsOut, StandardCharsets.UTF_8);
        assertThat(manifestText).doesNotContain(STDOUT_MARKER, "ACME-I-0042", "project_id", "projectId");
        assertThat(resultsText).doesNotContain(STDOUT_MARKER, "ACME-T-0001", "ACME-I-0042", "second line", "project_id");

        List<TestRecord> parsedManifest = parseWithVeridger(manifestOut);
        assertThat(parsedManifest.getFirst()).isInstanceOfSatisfying(Header.class, h -> {
            assertThat(h.tool()).isEqualTo("veridger-junit5-adapter");
            assertThat(h.toolVersion()).isEqualTo(VERSION);
        });
        Map<String, CaseLine> casesByRef = parsedManifest.stream()
                .filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast)
                .collect(Collectors.toMap(c -> c.testRef().value(), Function.identity()));

        String samplePrefix = SampleTestCase.class.getName() + ".";
        assertThat(casesByRef.get(samplePrefix + "addsItem()")).satisfies(c -> {
            assertThat(c.caseKind()).isEqualTo("UNIT");
            assertThat(c.framework()).isEqualTo("junit5");
            // QA prose preserves ledger IDs in title and purpose for requirement traceability
            assertThat(c.title()).isEqualTo("adds item cleanly (ACME-T-0001)");
            assertThat(c.purpose()).isEqualTo("adds item cleanly (ACME-T-0001)");
            assertThat(c.tags()).containsExactly("fast", "suite-tag", "veridger-fixture");
            assertThat(c.disabled()).isFalse();
            assertThat(c.path()).endsWith("VeridgerTestExecutionListenerTest.java");
        });
        assertThat(casesByRef.get(samplePrefix + "disabledMethod()").disabled()).isTrue();
        assertThat(casesByRef.get(samplePrefix + "disabledParameterized(String)").disabled()).isTrue();
        assertThat(casesByRef.get(samplePrefix + "abortedAtRuntime()").disabled()).isFalse();
        assertThat(casesByRef.get(DisabledClassTestCase.class.getName() + ".neverRuns()").disabled()).isTrue();
        assertThat(casesByRef).containsKeys(
                samplePrefix + "parameterized(int)",
                samplePrefix + "dynamicFactory()",
                SampleTestCase.NestedGroup.class.getName() + ".insideNested()");
        assertThat(casesByRef.keySet()).noneMatch(k -> k.contains("[#1]") || k.contains("[#2]"));

        List<TestRecord> parsedResults = parseWithVeridger(resultsOut);
        Map<String, ResultLine> resultsByRef = parsedResults.stream()
                .filter(ResultLine.class::isInstance)
                .map(ResultLine.class::cast)
                .collect(Collectors.toMap(r -> Objects.requireNonNull(r.testRef()).value(), Function.identity()));

        assertThat(resultsByRef.get(samplePrefix + "addsItem()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isFalse();
            assertThat(r.attempts()).isEqualTo(1);
            assertThat(r.durationMs()).isEqualTo(5L);
            assertThat(r.message()).isNull();
        });
        assertThat(resultsByRef.get(samplePrefix + "failsAssertion()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.FAIL);
            assertThat(r.message()).isEqualTo("expected 2 but got 1 for [id]");
        });
        assertThat(resultsByRef.get(samplePrefix + "throwsUnexpectedError()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.ERROR);
            assertThat(r.message()).isEqualTo("broken state");
        });
        assertThat(resultsByRef.get(samplePrefix + "disabledMethod()").outcome()).isEqualTo(TestOutcome.SKIP);
        assertThat(resultsByRef.get(samplePrefix + "abortedAtRuntime()").outcome()).isEqualTo(TestOutcome.SKIP);
        assertThat(resultsByRef.get(DisabledClassTestCase.class.getName() + ".neverRuns()").outcome())
                .isEqualTo(TestOutcome.SKIP);
        assertThat(resultsByRef.get(BrokenBeforeAllTestCase.class.getName() + ".blockedByBeforeAll()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.ERROR);
            assertThat(r.message()).isEqualTo("beforeAll exploded");
        });
        assertThat(resultsByRef.get(AbortedBeforeAllTestCase.class.getName() + ".skippedByBeforeAll()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.SKIP);
            assertThat(r.message()).contains("env skipped");
        });
        assertThat(resultsByRef.get(NullMessageErrorTestCase.class.getName() + ".throwsWithoutMessage()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.ERROR);
            assertThat(r.message()).isEqualTo("NullPointerException");
        });

        assertThat(canonicalRoundTrip(parsedManifest)).isEqualTo(manifestText);
        assertThat(canonicalRoundTrip(parsedResults)).isEqualTo(resultsText);
    }

    @Test
    @DisplayName("A listener without a fixed configuration reads its settings at each test plan, takes the kind from the kind map of the project root, and resets accumulated state when an output path changes")
    void settingsAreReadAtEachPlanAndAChangedOutputResets() throws Exception {
        Files.writeString(tmp.resolve(TestKindMap.FILE_NAME), "** = INT\n", StandardCharsets.UTF_8);
        Path manifest1 = tmp.resolve("env-manifest-1.ndjson");
        Path out1 = tmp.resolve("env-out-1.ndjson");
        Path out2 = tmp.resolve("env-out-2.ndjson");
        Path source = tmp.resolve("custom-src/" + VeridgerTestExecutionListenerTest.class.getName().replace('.', '/') + ".java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "// the source of the suites\n", StandardCharsets.UTF_8);
        Map<String, String> settings = new HashMap<>();
        settings.put(VeridgerTestExecutionListener.PROP_MANIFEST_OUT, manifest1.toString());
        settings.put(VeridgerTestExecutionListener.PROP_RESULTS_OUT, out1.toString());
        settings.put(VeridgerTestExecutionListener.PROP_PROJECT_ROOT, tmp.toString());
        settings.put(VeridgerTestExecutionListener.PROP_FRAMEWORK, "junit5");
        settings.put(VeridgerTestExecutionListener.PROP_TOOL_NAME, "custom-tool");
        settings.put(VeridgerTestExecutionListener.PROP_TOOL_VERSION, VERSION);
        // An environment variable stands in for a property that is not set.
        settings.put(VeridgerTestExecutionListener.ENV_SOURCE_ROOTS, "custom-src");
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener(
                (property, variable) -> settings.containsKey(property) ? settings.get(property) : settings.get(variable),
                () -> 0L, ManifestFormat.MAX_CASES);

        RETRY_COUNTER.get().set(10);
        LauncherFactory.create().execute(
                LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                        .selectors(DiscoverySelectors.selectClass(FlakyTestCase.class))
                        .build(),
                listener);
        List<TestRecord> parsedMan1 = parseWithVeridger(manifest1);
        assertThat(parsedMan1.getFirst()).isInstanceOfSatisfying(Header.class,
                h -> assertThat(h.tool()).isEqualTo("custom-tool"));
        assertThat(((CaseLine) parsedMan1.get(1)).caseKind()).isEqualTo("INT");
        assertThat(((CaseLine) parsedMan1.get(1)).path())
                .isEqualTo(tmp.relativize(source).toString().replace('\\', '/'));
        assertThat(parseWithVeridger(out1)).hasSize(2);

        settings.remove(VeridgerTestExecutionListener.PROP_MANIFEST_OUT);
        settings.put(VeridgerTestExecutionListener.PROP_RESULTS_OUT, out2.toString());
        LauncherFactory.create().execute(
                LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                        .selectors(DiscoverySelectors.selectClass(NullMessageErrorTestCase.class))
                        .build(),
                listener);
        List<TestRecord> second = parseWithVeridger(out2);
        assertThat(second).hasSize(2);
        assertThat(Objects.requireNonNull(((ResultLine) second.get(1)).testRef()).value())
                .isEqualTo(NullMessageErrorTestCase.class.getName() + ".throwsWithoutMessage()");

        settings.remove(VeridgerTestExecutionListener.PROP_RESULTS_OUT);
        Path untouched = tmp.resolve("untouched.ndjson");
        LauncherFactory.create().execute(
                LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                        .selectors(DiscoverySelectors.selectClass(NullMessageErrorTestCase.class))
                        .build(),
                listener);
        assertThat(untouched).as("without an output the listener is dormant").doesNotExist();
        assertThat(parseWithVeridger(out2)).as("a dormant plan leaves the files of the last one").hasSize(2);
    }

    @Test
    @DisplayName("Multiple TestPlan executions in the same JVM fold fail-then-pass retries into PASS with flaky=true and attempts=2")
    void retriesAcrossExecutionsFoldIntoFlakyPass() throws Exception {
        RETRY_COUNTER.get().set(0);
        Path resultsOut = tmp.resolve("flaky-results.ndjson");
        AtomicLong fakeClock = new AtomicLong(0L);
        VeridgerTestExecutionListener.Config config = new VeridgerTestExecutionListener.Config(
                null,
                resultsOut.toString(),
                RepoRoot.path(),
                "junit5",
                "veridger-maven-adapter",
                VERSION,
                List.of(RepoRoot.TEST_SOURCES));
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener(config,
                () -> fakeClock.addAndGet(10_000_000L));

        LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(DiscoverySelectors.selectClass(FlakyTestCase.class))
                .build();
        Launcher launcher = LauncherFactory.create();
        launcher.execute(request, listener);
        launcher.execute(request, listener);

        List<TestRecord> parsed = parseWithVeridger(resultsOut);
        List<ResultLine> results = parsed.stream().filter(ResultLine.class::isInstance).map(ResultLine.class::cast)
                .toList();
        assertThat(results).hasSize(1);
        assertThat(results.getFirst()).satisfies(r -> {
            assertThat(Objects.requireNonNull(r.testRef()).value())
                    .isEqualTo(FlakyTestCase.class.getName() + ".stabilizesOnSecondAttempt()");
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isTrue();
            assertThat(r.attempts()).isEqualTo(2);
            assertThat(r.durationMs()).isEqualTo(20L);
            assertThat(r.message()).isEqualTo("transient failure [id]");
        });
    }

    @Test
    @DisplayName("A test that never ran because its container failed gets the error even when another test with the same test_ref passed")
    void aFailedContainerIsNotHiddenByAPassingTestOfTheSameRef() throws Exception {
        Path resultsOut = tmp.resolve("shared-ref-results.ndjson");
        VeridgerTestExecutionListener.Config config = new VeridgerTestExecutionListener.Config(null, resultsOut.toString(),
                RepoRoot.path(), "junit5", null, null, List.of(RepoRoot.TEST_SOURCES));
        LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                .configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(DiscoverySelectors.selectClass(SharedRefTestCase.class)).build(),
                new VeridgerTestExecutionListener(config, () -> 0L));

        List<ResultLine> results = parseWithVeridger(resultsOut).stream().filter(ResultLine.class::isInstance)
                .map(ResultLine.class::cast).toList();
        assertThat(results).singleElement().satisfies(r -> {
            assertThat(Objects.requireNonNull(r.testRef()).value()).isEqualTo("shared.ref");
            assertThat(r.outcome()).isEqualTo(TestOutcome.ERROR);
            assertThat(r.flaky()).isFalse();
            assertThat(r.attempts()).isEqualTo(2);
            assertThat(r.message()).isEqualTo("nested setup exploded");
        });
    }

    @Tag("veridger-fixture")
    static class BrokenAfterAllTestCase {
        @Test
        void passes() {
            assertThat(true).isTrue();
        }

        @Test
        @Disabled("disabled in source")
        void disabledMethod() {
            fail("must not run");
        }

        @AfterAll
        static void failTearDown() {
            throw new IllegalStateException("afterAll exploded");
        }
    }

    /** Dynamic tests whose source fails after the first of them, in the factory and in a container of it. */
    @Tag("veridger-fixture")
    static class BrokenDynamicTestCase {
        @TestFactory
        Stream<DynamicTest> streamBreaks() {
            return breaksAfterOne();
        }

        @TestFactory
        Stream<DynamicNode> containerBreaks() {
            return Stream.of(DynamicTest.dynamicTest("before", () -> assertThat(true).isTrue()),
                    DynamicContainer.dynamicContainer("broken", breaksAfterOne()));
        }

        private static Stream<DynamicTest> breaksAfterOne() {
            return Stream.of(1, 2).map(i -> {
                if (i == 2) {
                    throw new IllegalStateException("source exploded");
                }
                return DynamicTest.dynamicTest("passes", () -> assertThat(true).isTrue());
            });
        }
    }

    @Tag("veridger-fixture")
    static class BrokenBeforeAllOfInvocationsTestCase {
        @BeforeAll
        static void failSetup() {
            throw new IllegalStateException("beforeAll exploded");
        }

        @ParameterizedTest
        @ValueSource(ints = { 1, 2 })
        void parameterized(int value) {
            fail("must not run: " + value);
        }

        @TestFactory
        Stream<DynamicTest> factory() {
            return Stream.of(DynamicTest.dynamicTest("one", () -> fail("must not run")));
        }
    }

    /** The tear-down fails in the first plan of a thread and succeeds in the next one. */
    @Tag("veridger-fixture")
    static class TearDownPassesOnRetryTestCase {
        @Test
        void passes() {
            assertThat(true).isTrue();
        }

        @AfterAll
        static void tearDown() {
            if (RETRY_COUNTER.get().incrementAndGet() == 1) {
                throw new IllegalStateException("tear-down exploded once");
            }
        }
    }

    /** The adapter knows a retry template by the simple name of its annotation. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @TestTemplate
    @ExtendWith(TestRefEquivalenceTest.TwoInvocations.class)
    @interface RetryingTest {
    }

    /** Two retry templates of one {@code test_ref}: one passes when it is tried again, the other fails every time. */
    @Tag("veridger-fixture")
    static class SharedRetryTestCase {
        private static final ThreadLocal<AtomicInteger> TRIES = ThreadLocal.withInitial(AtomicInteger::new);

        @RetryingTest
        @VeridgerCase(testRef = "shared.retry.ref")
        void passesOnRetry() {
            assertThat(TRIES.get().getAndIncrement() % 2).as("number of the try").isEqualTo(1);
        }

        @RetryingTest
        @VeridgerCase(testRef = "shared.retry.ref")
        void failsEveryTime() {
            fail("fails every time");
        }

        @RetryingTest
        void aloneAndPassesOnRetry() {
            assertThat(TRIES.get().getAndIncrement() % 2).as("number of the try").isEqualTo(1);
        }
    }

    /** Runs {@code suite} as often as told with one listener; the results by {@code test_ref}. */
    private Map<String, ResultLine> resultsOf(Class<?> suite, int runs) throws Exception {
        Path resultsOut = tmp.resolve("results.ndjson");
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener(new VeridgerTestExecutionListener.Config(
                null, resultsOut.toString(), tmp, null, null, null, List.of()), () -> 0L);
        for (int run = 0; run < runs; run++) {
            LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                    .configurationParameter(PARALLEL_ENABLED, "false")
                    .selectors(DiscoverySelectors.selectClass(suite)).build(), listener);
        }
        return parseWithVeridger(resultsOut).stream().filter(ResultLine.class::isInstance).map(ResultLine.class::cast)
                .collect(Collectors.toMap(r -> Objects.requireNonNull(r.testRef()).value(), Function.identity()));
    }

    private static void assertError(@Nullable ResultLine result, String message) {
        assertThat(result).isNotNull().satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.ERROR);
            assertThat(r.flaky()).isFalse();
            assertThat(r.message()).isEqualTo(message);
        });
    }

    @Test
    @DisplayName("A tear-down of the class that fails after its tests passed turns their results into errors, and a disabled test stays skipped")
    void aFailedAfterAllIsNotHiddenByPassedTests() throws Exception {
        Map<String, ResultLine> results = resultsOf(BrokenAfterAllTestCase.class, 1);

        assertThat(results).hasSize(2);
        assertError(results.get(BrokenAfterAllTestCase.class.getName() + ".passes()"), "afterAll exploded");
        assertThat(results.get(BrokenAfterAllTestCase.class.getName() + ".disabledMethod()").outcome())
                .isEqualTo(TestOutcome.SKIP);
    }

    @Test
    @DisplayName("A source of dynamic tests that fails after some of them passed is an error of the factory")
    void aBrokenSourceOfDynamicTestsIsAnError() throws Exception {
        Map<String, ResultLine> results = resultsOf(BrokenDynamicTestCase.class, 1);

        assertThat(results).hasSize(2);
        assertError(results.get(BrokenDynamicTestCase.class.getName() + ".streamBreaks()"), "source exploded");
        assertError(results.get(BrokenDynamicTestCase.class.getName() + ".containerBreaks()"), "source exploded");
    }

    @Test
    @DisplayName("Parameterized and dynamic tests whose invocations never came because the setup of the class failed get the error")
    void testsWithoutInvocationsGetTheErrorOfTheirClass() throws Exception {
        Map<String, ResultLine> results = resultsOf(BrokenBeforeAllOfInvocationsTestCase.class, 1);

        assertThat(results).hasSize(2);
        assertError(results.get(BrokenBeforeAllOfInvocationsTestCase.class.getName() + ".parameterized(int)"),
                "beforeAll exploded");
        assertError(results.get(BrokenBeforeAllOfInvocationsTestCase.class.getName() + ".factory()"), "beforeAll exploded");
    }

    @Test
    @DisplayName("A tear-down that fails in one test plan and succeeds in the next is a flaky pass")
    void aTearDownThatPassesOnRetryIsFlaky() throws Exception {
        RETRY_COUNTER.get().set(0);

        Map<String, ResultLine> results = resultsOf(TearDownPassesOnRetryTestCase.class, 2);

        assertThat(results.get(TearDownPassesOnRetryTestCase.class.getName() + ".passes()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isTrue();
            assertThat(r.message()).isEqualTo("tear-down exploded once");
        });
    }

    @Test
    @DisplayName("Two retry templates that share a test_ref are folded apart: one that never passes is not hidden by the other")
    void retryTemplatesOfOneRefFoldApart() throws Exception {
        SharedRetryTestCase.TRIES.get().set(0);

        Map<String, ResultLine> results = resultsOf(SharedRetryTestCase.class, 1);

        assertThat(results.get("shared.retry.ref")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.FAIL);
            assertThat(r.flaky()).isFalse();
            assertThat(r.message()).isEqualTo("fails every time");
        });
        assertThat(results.get(SharedRetryTestCase.class.getName() + ".aloneAndPassesOnRetry()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isTrue();
            assertThat(r.attempts()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("Listener is thread-safe under concurrent execution callbacks and stays dormant when unconfigured")
    void concurrentCallbacksAndDormantMode() throws Exception {
        VeridgerTestExecutionListener dormant = new VeridgerTestExecutionListener(
                new VeridgerTestExecutionListener.Config(null, null, tmp, null, null, null, null),
                () -> 0L);
        LauncherDiscoveryRequest req = LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(DiscoverySelectors.selectClass(SampleTestCase.class))
                .build();
        LauncherFactory.create().execute(req, dormant);
        try (var list = Files.list(tmp)) {
            assertThat(list.filter(p -> !p.getFileName().toString().equals(TestKindMap.FILE_NAME)).toList()).isEmpty();
        }

        VeridgerTestExecutionListener brokenOut = new VeridgerTestExecutionListener(
                new VeridgerTestExecutionListener.Config(tmp.toString(), null, tmp, "junit5", null, null, null),
                () -> 0L);
        TestPlan brokenPlan = LauncherFactory.create().discover(
                LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                        .selectors(DiscoverySelectors.selectClass(FlakyTestCase.class))
                        .build());
        brokenOut.testPlanExecutionStarted(brokenPlan);
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> brokenOut.testPlanExecutionFinished(brokenPlan)))
                .isInstanceOf(java.io.UncheckedIOException.class);

        Path resultsOut = tmp.resolve("parallel-results.ndjson");
        VeridgerTestExecutionListener parallelListener = new VeridgerTestExecutionListener(
                new VeridgerTestExecutionListener.Config(null, resultsOut.toString(), tmp, "junit5", null, null, null),
                System::nanoTime);
        TestPlan plan = LauncherFactory.create().discover(
                LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                        .selectors(DiscoverySelectors.selectClass(SampleTestCase.class))
                        .build());
        List<TestIdentifier> tests = plan.getRoots().stream()
                .flatMap(r -> plan.getDescendants(r).stream())
                .filter(TestIdentifier::isTest)
                .toList();

        parallelListener.testPlanExecutionStarted(plan);
        CountDownLatch gate = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (TestIdentifier id : tests) {
                    futures.add(pool.submit(() -> {
                        try {
                            gate.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        parallelListener.executionStarted(id);
                        parallelListener.executionFinished(id, TestExecutionResult.successful());
                    }));
                }
                gate.countDown();
                for (Future<?> f : futures) {
                    f.get();
                }
            } finally {
                pool.shutdownNow();
            }
        }
        parallelListener.testPlanExecutionFinished(plan);

        List<TestRecord> parsed = parseWithVeridger(resultsOut);
        long resultCount = parsed.stream().filter(ResultLine.class::isInstance).count();
        assertThat(resultCount).isEqualTo(tests.size());
    }

    private static final ConfigurationParameters EMPTY_PARAMS = new ConfigurationParameters() {
        @Override
        public Optional<String> get(String key) {
            return Optional.empty();
        }

        @Override
        public Optional<Boolean> getBoolean(String key) {
            return Optional.empty();
        }

        @Override
        public Set<String> keySet() {
            return Set.of();
        }
    };

    private static final OutputDirectoryCreator NOOP_OUTPUT_CREATOR = new OutputDirectoryCreator() {
        @Override
        public Path getRootDirectory() {
            return Path.of(".");
        }

        @Override
        public Path createOutputDirectory(TestDescriptor testDescriptor) {
            return Path.of(".");
        }
    };

    private static final class SyntheticDescriptor extends AbstractTestDescriptor {
        private final Type type;

        SyntheticDescriptor(UniqueId id, String displayName, Type type, @Nullable TestSource source) {
            super(id, displayName, source);
            this.type = type;
        }

        @Override
        public Type getType() {
            return type;
        }
    }

    @Test
    @DisplayName("Listener publishes activeConfig via volatile, upgrades existing cases to disabled=true, and enforces MAX_CASES cap")
    void volatileVisibilityDisabledUpgradeAndMaxCasesCap() throws Exception {
        assertThat(Modifier.isVolatile(
                VeridgerTestExecutionListener.class.getDeclaredField("activeConfig").getModifiers()))
                .as("activeConfig must be volatile for safe cross-thread reads in executionStarted")
                .isTrue();

        // 1. Disabled upgrade propagation: a case first registered as disabled=false is upgraded to disabled=true
        // when later encountered under a @Disabled container or skipped container.
        Path manifestOut = tmp.resolve("disabled-upgrade-manifest.ndjson");
        Path resultsOut = tmp.resolve("disabled-upgrade-results.ndjson");
        VeridgerTestExecutionListener.Config upgradeConfig = new VeridgerTestExecutionListener.Config(
                manifestOut.toString(), resultsOut.toString(), tmp, "junit5", null, null, List.of(RepoRoot.TEST_SOURCES));
        VeridgerTestExecutionListener upgradeListener = new VeridgerTestExecutionListener(upgradeConfig, () -> 0L);

        MethodSource sharedMethod = MethodSource.from(FlakyTestCase.class.getName(), "stabilizesOnSecondAttempt");
        EngineDescriptor engine1 = new EngineDescriptor(UniqueId.forEngine("synth"), "Synth");
        SyntheticDescriptor activeContainer = new SyntheticDescriptor(
                engine1.getUniqueId().append("class", "Active"), "Active", TestDescriptor.Type.CONTAINER, null);
        SyntheticDescriptor activeTest = new SyntheticDescriptor(
                activeContainer.getUniqueId().append("method", "m1"), "m1", TestDescriptor.Type.TEST, sharedMethod);
        activeContainer.addChild(activeTest);
        engine1.addChild(activeContainer);
        TestPlan plan1 = TestPlan.from(false, Set.of(engine1), EMPTY_PARAMS, NOOP_OUTPUT_CREATOR);

        upgradeListener.testPlanExecutionStarted(plan1);
        upgradeListener.testPlanExecutionFinished(plan1);
        CaseLine before = parseWithVeridger(manifestOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).findFirst().orElseThrow();
        assertThat(before.disabled()).isFalse();

        EngineDescriptor engine2 = new EngineDescriptor(UniqueId.forEngine("synth"), "Synth");
        SyntheticDescriptor disabledContainer = new SyntheticDescriptor(
                engine2.getUniqueId().append("class", "DisabledClassTestCase"), "DisabledClassTestCase",
                TestDescriptor.Type.CONTAINER, ClassSource.from(DisabledClassTestCase.class));
        SyntheticDescriptor nowDisabledTest = new SyntheticDescriptor(
                disabledContainer.getUniqueId().append("method", "m1"), "m1", TestDescriptor.Type.TEST, sharedMethod);
        disabledContainer.addChild(nowDisabledTest);
        engine2.addChild(disabledContainer);
        TestPlan plan2 = TestPlan.from(false, Set.of(engine2), EMPTY_PARAMS, NOOP_OUTPUT_CREATOR);

        upgradeListener.testPlanExecutionStarted(plan2);
        upgradeListener.executionSkipped(plan2.getTestIdentifier(disabledContainer.getUniqueId()), "disabled class");
        upgradeListener.testPlanExecutionFinished(plan2);

        CaseLine after = parseWithVeridger(manifestOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).findFirst().orElseThrow();
        assertThat(after.disabled()).as("re-registering an existing case as disabled must upgrade disabled to true")
                .isTrue();

        // 2. MAX_CASES cap enforcement on both invalid cap configuration and excess case registration.
        assertThatThrownBy(() -> new VeridgerTestExecutionListener(upgradeConfig, () -> 0L, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new VeridgerTestExecutionListener(upgradeConfig, () -> 0L, ManifestFormat.MAX_CASES + 1))
                .isInstanceOf(IllegalArgumentException.class);

        EngineDescriptor capEngine = new EngineDescriptor(UniqueId.forEngine("cap"), "Cap");
        SyntheticDescriptor t1 = new SyntheticDescriptor(
                capEngine.getUniqueId().append("test", "t1"), "t1", TestDescriptor.Type.TEST, null);
        SyntheticDescriptor t2 = new SyntheticDescriptor(
                capEngine.getUniqueId().append("test", "t2"), "t2", TestDescriptor.Type.TEST, null);
        SyntheticDescriptor t3 = new SyntheticDescriptor(
                capEngine.getUniqueId().append("test", "t3"), "t3", TestDescriptor.Type.TEST, null);
        capEngine.addChild(t1);
        capEngine.addChild(t2);
        capEngine.addChild(t3);
        TestPlan threeCasePlan = TestPlan.from(false, Set.of(capEngine), EMPTY_PARAMS, NOOP_OUTPUT_CREATOR);

        VeridgerTestExecutionListener capped = new VeridgerTestExecutionListener(upgradeConfig, () -> 0L, 2);
        assertThatThrownBy(() -> capped.testPlanExecutionStarted(threeCasePlan))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exceeds limit 2");

        // Exactly 2 cases fit cleanly without throwing.
        EngineDescriptor twoEngine = new EngineDescriptor(UniqueId.forEngine("two"), "Two");
        SyntheticDescriptor a1 = new SyntheticDescriptor(
                twoEngine.getUniqueId().append("test", "a1"), "a1", TestDescriptor.Type.TEST, null);
        SyntheticDescriptor a2 = new SyntheticDescriptor(
                twoEngine.getUniqueId().append("test", "a2"), "a2", TestDescriptor.Type.TEST, null);
        twoEngine.addChild(a1);
        twoEngine.addChild(a2);
        TestPlan twoCasePlan = TestPlan.from(false, Set.of(twoEngine), EMPTY_PARAMS, NOOP_OUTPUT_CREATOR);
        VeridgerTestExecutionListener fits = new VeridgerTestExecutionListener(upgradeConfig, () -> 0L, 2);
        fits.testPlanExecutionStarted(twoCasePlan);
        fits.executionFinished(twoCasePlan.getTestIdentifier(a1.getUniqueId()), TestExecutionResult.successful());
        fits.executionFinished(twoCasePlan.getTestIdentifier(a2.getUniqueId()), TestExecutionResult.successful());
        fits.testPlanExecutionFinished(twoCasePlan);
        assertThat(parseWithVeridger(resultsOut).stream().filter(ResultLine.class::isInstance)).hasSize(2);
    }

    @org.junit.jupiter.api.Tag("veridger-fixture")
    static final class MixedParameterizedTestCase {
        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(ints = { 1, 2 })
        @DisplayName("Mixed param display name")
        void failsOneParamPassesAnother(int n) {
            assertThat(n).as("param 1 failed").isEqualTo(2);
        }
    }

    /** A signature only, without {@code @Test}, so that the discovery of the package never meets an invalid kind. */
    interface InvalidKindHolder {
        @VeridgerCase(kind = "invalid-lower")
        void badKindTest();
    }

    @Test
    @DisplayName("Parameterized test with one failing invocation folds to FAIL (never false flaky PASS) and matches discovery test_ref")
    void parameterizedMixedOutcomeFoldsToFailNotFlaky() throws Exception {
        Path manifestOut = tmp.resolve("mixed-manifest.ndjson");
        Path resultsOut = tmp.resolve("mixed-results.ndjson");
        Path discoveredOut = tmp.resolve("mixed-discovered.ndjson");

        int discovered = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + discoveredOut,
                "--root=" + RepoRoot.path(),
                "--select-class=" + MixedParameterizedTestCase.class.getName()
        });
        assertThat(discovered).isEqualTo(1);

        VeridgerTestExecutionListener.Config cfg = new VeridgerTestExecutionListener.Config(
                manifestOut.toString(), resultsOut.toString(), tmp, "junit5", "veridger-junit5-adapter", VERSION,
                List.of());
        LauncherFactory.create().execute(
                LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                        .selectors(DiscoverySelectors.selectClass(MixedParameterizedTestCase.class))
                        .build(),
                new VeridgerTestExecutionListener(cfg, () -> 0L));

        String expectedRef = MixedParameterizedTestCase.class.getName() + ".failsOneParamPassesAnother(int)";
        List<CaseLine> discCases = parseWithVeridger(discoveredOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        List<ResultLine> runResults = parseWithVeridger(resultsOut).stream()
                .filter(ResultLine.class::isInstance).map(ResultLine.class::cast).toList();
        assertThat(discCases).extracting(c -> c.testRef().value()).containsExactly(expectedRef);
        assertThat(runResults).hasSize(1);
        assertThat(runResults.getFirst()).satisfies(r -> {
            assertThat(Objects.requireNonNull(r.testRef()).value()).isEqualTo(expectedRef);
            assertThat(r.outcome()).isEqualTo(TestOutcome.FAIL);
            assertThat(r.flaky()).isFalse();
            assertThat(r.attempts()).isEqualTo(2);
            assertThat(r.message()).contains("param 1 failed");
        });
    }

    @Test
    @DisplayName("Adapter validation, config, maxCases, and write failures clear stale outputs even when Launcher catches listener exceptions")
    void adapterFailuresClearStaleOutputsUnderLauncher() throws Exception {
        String staleContent = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"stale\"}\n";

        // 1) Invalid @VeridgerCase(kind) clears stale outputs and prevents partial/valid output emission
        Path m1 = tmp.resolve("bad-kind-m.ndjson");
        Path r1 = tmp.resolve("bad-kind-r.ndjson");
        Files.writeString(m1, staleContent, StandardCharsets.UTF_8);
        Files.writeString(r1, staleContent, StandardCharsets.UTF_8);
        VeridgerTestExecutionListener.Config cfg1 = new VeridgerTestExecutionListener.Config(
                m1.toString(), r1.toString(), tmp, "junit5", "t", VERSION, List.of());
        EngineDescriptor badKindEngine = new EngineDescriptor(UniqueId.forEngine("bad-kind"), "BadKind");
        SyntheticDescriptor badKindDesc = new SyntheticDescriptor(
                badKindEngine.getUniqueId().append("method", "badKindTest()"),
                "badKindTest()",
                TestDescriptor.Type.TEST,
                MethodSource.from(InvalidKindHolder.class, InvalidKindHolder.class.getDeclaredMethod("badKindTest")));
        badKindEngine.addChild(badKindDesc);
        TestPlan badKindPlan = TestPlan.from(false, Set.of(badKindEngine), EMPTY_PARAMS, NOOP_OUTPUT_CREATOR);
        VeridgerTestExecutionListener badKindListener = new VeridgerTestExecutionListener(cfg1, () -> 0L);
        assertThatThrownBy(() -> badKindListener.testPlanExecutionStarted(badKindPlan))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid case_kind");
        assertThatThrownBy(() -> badKindListener.testPlanExecutionFinished(badKindPlan))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid case_kind");
        assertThat(m1).doesNotExist();
        assertThat(r1).doesNotExist();

        // 2) An invalid kind map at the project root, named by the settings of a listener without a fixed configuration
        Path m2 = tmp.resolve("bad-def-m.ndjson");
        Path r2 = tmp.resolve("bad-def-r.ndjson");
        Files.writeString(m2, staleContent, StandardCharsets.UTF_8);
        Files.writeString(r2, staleContent, StandardCharsets.UTF_8);
        Path badRoot = Files.createDirectory(tmp.resolve("bad-kind-root"));
        Files.writeString(badRoot.resolve(TestKindMap.FILE_NAME), "** = bad-kind\n", StandardCharsets.UTF_8);
        Map<String, String> badRootSettings = Map.of(
                VeridgerTestExecutionListener.PROP_MANIFEST_OUT, m2.toString(),
                VeridgerTestExecutionListener.PROP_RESULTS_OUT, r2.toString(),
                VeridgerTestExecutionListener.PROP_PROJECT_ROOT, badRoot.toString());
        LauncherFactory.create().execute(
                LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                        .selectors(DiscoverySelectors.selectClass(FlakyTestCase.class))
                        .build(),
                new VeridgerTestExecutionListener((property, _) -> badRootSettings.get(property), () -> 0L,
                        ManifestFormat.MAX_CASES));
        assertThat(m2).doesNotExist();
        assertThat(r2).doesNotExist();

        // 3) Output write failure (manifest points to directory) clears stale results file
        Path dirAsManifest = Files.createDirectory(tmp.resolve("manifest-is-dir"));
        Path r3 = tmp.resolve("write-fail-r.ndjson");
        Files.writeString(r3, staleContent, StandardCharsets.UTF_8);
        VeridgerTestExecutionListener.Config cfg3 = new VeridgerTestExecutionListener.Config(
                dirAsManifest.toString(), r3.toString(), tmp, "junit5", "t", VERSION, List.of());
        LauncherFactory.create().execute(
                LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                        .selectors(DiscoverySelectors.selectClass(FlakyTestCase.class))
                        .build(),
                new VeridgerTestExecutionListener(cfg3, () -> 0L));
        assertThat(r3).doesNotExist();

        // 4) maxCases exceeded clears stale output files
        Path m4 = tmp.resolve("cap-m.ndjson");
        Path r4 = tmp.resolve("cap-r.ndjson");
        Files.writeString(m4, staleContent, StandardCharsets.UTF_8);
        Files.writeString(r4, staleContent, StandardCharsets.UTF_8);
        VeridgerTestExecutionListener.Config cfg4 = new VeridgerTestExecutionListener.Config(
                m4.toString(), r4.toString(), tmp, "junit5", "t", VERSION, List.of());
        LauncherFactory.create().execute(
                LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                        .selectors(DiscoverySelectors.selectClass(SampleTestCase.class))
                        .build(),
                new VeridgerTestExecutionListener(cfg4, () -> 0L, 1));
        assertThat(m4).doesNotExist();
        assertThat(r4).doesNotExist();
    }

    static List<TestRecord> parseWithVeridger(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        List<TestRecord> records = new ArrayList<>();
        try (InputStream raw = new ByteArrayInputStream(bytes);
                TestFileInput.Opened opened = TestFileInput.open(raw, bytes.length)) {
            assertThat(opened.syntax()).isEqualTo(TestFileSyntax.NDJSON);
            TestNdjsonReader.read(opened.content(), records::add);
        }
        return records;
    }

    static String canonicalRoundTrip(List<TestRecord> records) throws IOException {
        StringWriter out = new StringWriter();
        TestNdjsonWriter writer = new TestNdjsonWriter(out);
        for (TestRecord record : records) {
            writer.write(record);
        }
        return out.toString();
    }
}
