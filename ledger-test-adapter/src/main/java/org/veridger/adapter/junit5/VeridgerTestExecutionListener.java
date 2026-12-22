// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * JUnit Platform {@link TestExecutionListener} that writes Veridger test manifest v2 ({@code kind="case"}) and/or
 * result ({@code kind="result"}) NDJSON files with zero network calls.
 *
 * <p>Registered automatically via {@code META-INF/services/org.junit.platform.launcher.TestExecutionListener} and
 * remains dormant unless at least one of {@code veridger.manifest.out} / {@code VERIDGER_MANIFEST_OUT} or
 * {@code veridger.results.out} / {@code VERIDGER_RESULTS_OUT} is configured.
 *
 * <p>The JUnit Platform logs an exception that a listener throws and goes on, so a refused annotation, kind map or
 * output never fails the build by itself: the listener then clears the files it was asked to write (deletes them, or
 * empties them when they cannot be deleted), so that no earlier run and no partial run is left behind as the current
 * one.
 *
 * <p>Thread-safe under JUnit 5 parallel execution and accumulates attempts across multiple {@link TestPlan} cycles
 * within the same JVM (for example Surefire {@code rerunFailingTestsCount}), also when each cycle has a launcher, and so a
 * listener, of its own.
 */
public final class VeridgerTestExecutionListener implements TestExecutionListener {

    public static final String PROP_MANIFEST_OUT = "veridger.manifest.out";
    public static final String ENV_MANIFEST_OUT = "VERIDGER_MANIFEST_OUT";

    public static final String PROP_RESULTS_OUT = "veridger.results.out";
    public static final String ENV_RESULTS_OUT = "VERIDGER_RESULTS_OUT";

    public static final String PROP_PROJECT_ROOT = "veridger.project.root";
    public static final String ENV_PROJECT_ROOT = "VERIDGER_PROJECT_ROOT";

    public static final String PROP_FRAMEWORK = "veridger.framework";
    public static final String ENV_FRAMEWORK = "VERIDGER_FRAMEWORK";


    public static final String PROP_TOOL_NAME = "veridger.tool.name";
    public static final String ENV_TOOL_NAME = "VERIDGER_TOOL_NAME";

    public static final String PROP_TOOL_VERSION = "veridger.tool.version";
    public static final String ENV_TOOL_VERSION = "VERIDGER_TOOL_VERSION";

    public static final String PROP_SOURCE_ROOTS = "veridger.source.roots";
    public static final String ENV_SOURCE_ROOTS = "VERIDGER_SOURCE_ROOTS";

    public static final String DEFAULT_FRAMEWORK = "junit5";
    public static final String DEFAULT_TOOL_NAME = "veridger-junit5-adapter";

    /** Where the listener reads its settings at the start of each test plan. */
    @FunctionalInterface
    interface Settings {

        /** The system properties of the JVM, else its environment variables. */
        Settings SYSTEM = (property, environmentVariable) -> {
            String value = System.getProperty(property);
            return value != null && !value.isBlank() ? value : System.getenv(environmentVariable);
        };

        /** The value named by {@code property}, else by {@code environmentVariable}; null when neither is set. */
        @Nullable String value(String property, String environmentVariable);
    }

    /** Immutable configuration for one listener session. */
    public record Config(@Nullable String manifestOut, @Nullable String resultsOut, Path projectRoot,
            String framework, String toolName, String toolVersion, List<String> sourceRoots) {

        public Config(@Nullable String manifestOut, @Nullable String resultsOut, @Nullable Path projectRoot,
                @Nullable String framework, @Nullable String toolName, @Nullable String toolVersion,
                @Nullable List<String> sourceRoots) {
            this.manifestOut = blankToNull(manifestOut);
            this.resultsOut = blankToNull(resultsOut);
            this.projectRoot = projectRoot == null ? Path.of("").toAbsolutePath().normalize()
                    : projectRoot.toAbsolutePath().normalize();
            String fw = blankToNull(framework);
            this.framework = Objects.requireNonNullElse(
                    ManifestFormat.sanitizeFramework(fw == null ? DEFAULT_FRAMEWORK : fw), DEFAULT_FRAMEWORK);
            String tool = blankToNull(toolName);
            this.toolName = tool == null ? DEFAULT_TOOL_NAME : tool;
            String ver = blankToNull(toolVersion);
            this.toolVersion = ver == null ? ManifestFormat.DEFAULT_TOOL_VERSION : ver;
            this.sourceRoots = sourceRoots == null ? List.of() : List.copyOf(sourceRoots);
        }

        /** The configuration that {@code settings} hold. */
        static Config from(Settings settings) {
            String manifest = setting(settings, PROP_MANIFEST_OUT, ENV_MANIFEST_OUT);
            String results = setting(settings, PROP_RESULTS_OUT, ENV_RESULTS_OUT);
            String root = setting(settings, PROP_PROJECT_ROOT, ENV_PROJECT_ROOT);
            String framework = setting(settings, PROP_FRAMEWORK, ENV_FRAMEWORK);
            String tool = setting(settings, PROP_TOOL_NAME, ENV_TOOL_NAME);
            String version = setting(settings, PROP_TOOL_VERSION, ENV_TOOL_VERSION);
            String roots = setting(settings, PROP_SOURCE_ROOTS, ENV_SOURCE_ROOTS);
            Path rootPath = root == null ? Path.of("").toAbsolutePath().normalize() : Path.of(root);
            return new Config(manifest, results, rootPath, framework, tool, version,
                    JUnitKeyBuilder.parseSourceRoots(roots));
        }

        public boolean enabled() {
            return manifestOut != null || resultsOut != null;
        }

        private static @Nullable String setting(Settings settings, String property, String envVar) {
            return blankToNull(settings.value(property, envVar));
        }

        private static @Nullable String blankToNull(@Nullable String raw) {
            if (raw == null) {
                return null;
            }
            String trimmed = raw.strip();
            return trimmed.isEmpty() ? null : trimmed;
        }
    }

    private final @Nullable Config fixedConfig;
    private final Settings settings;
    private final LongSupplier nanoClock;
    private final int maxCases;
    private final Object lock = new Object();
    private final AtomicReference<@Nullable FinishedPlan> finishedPlan;
    private final Map<String, Long> startNanosByUniqueId = new ConcurrentHashMap<>();
    private CaseCatalog catalog;
    private Map<String, ManifestFormat.ResultFold> foldsByRef = new LinkedHashMap<>();
    /**
     * The errors of containers that no result of a test can answer, by the unique id of the container, over all test plans:
     * only a later plan in which the same container succeeds makes them a retry that passed.
     */
    private Map<String, Set<ContainerError>> containerErrors = new HashMap<>();
    /** The unique ids of the tests that have a result in the current test plan. */
    private final Set<String> recordedIdsInCurrentPlan = new HashSet<>();

    /** Where the error of a container was recorded: the {@code test_ref} and the bucket of its fold. */
    private record ContainerError(String testRef, String bucket) {
    }

    /**
     * What the last finished test plan of a JVM recorded for its outputs. The next plan that writes the same outputs goes on
     * from it, whichever listener it has: a build that runs failed tests again starts a new launcher, which creates a new
     * listener. A plan takes it when it starts and leaves its own when it ends, so a launch inside a test, which starts while
     * the plan of that test runs, never adds to the records of that plan.
     */
    record FinishedPlan(@Nullable String manifestOut, @Nullable String resultsOut, CaseCatalog catalog,
            Map<String, ManifestFormat.ResultFold> foldsByRef, Map<String, Set<ContainerError>> containerErrors,
            @Nullable RuntimeException fatalError) {
    }

    /** The last finished plan of the listeners that the service loader creates in this JVM. */
    private static final AtomicReference<@Nullable FinishedPlan> FINISHED_PLAN_OF_JVM = new AtomicReference<>();

    private volatile @Nullable Config activeConfig;
    private volatile @Nullable RuntimeException fatalError;
    private @Nullable String lastManifestOut;
    private @Nullable String lastResultsOut;
    private @Nullable JUnitKeyBuilder keyBuilder;
    private @Nullable TestPlan currentPlan;

    /** Default no-arg constructor for {@link java.util.ServiceLoader}: the settings are the system properties and the environment. */
    public VeridgerTestExecutionListener() {
        this(null, Settings.SYSTEM, System::nanoTime, ManifestFormat.MAX_CASES, FINISHED_PLAN_OF_JVM);
    }

    /** Constructor with explicit configuration and deterministic clock for testing. */
    public VeridgerTestExecutionListener(Config config, LongSupplier nanoClock) {
        this(config, nanoClock, ManifestFormat.MAX_CASES);
    }

    VeridgerTestExecutionListener(Config config, LongSupplier nanoClock, int maxCases) {
        this(Objects.requireNonNull(config, "config is required"), Settings.SYSTEM, nanoClock, maxCases,
                new AtomicReference<>());
    }

    /** A listener that reads {@code settings} at the start of each test plan, as the default one reads the JVM. */
    VeridgerTestExecutionListener(Settings settings, LongSupplier nanoClock, int maxCases) {
        this(null, Objects.requireNonNull(settings, "settings are required"), nanoClock, maxCases, new AtomicReference<>());
    }

    private VeridgerTestExecutionListener(@Nullable Config config, Settings settings, LongSupplier nanoClock, int maxCases,
            AtomicReference<@Nullable FinishedPlan> finishedPlan) {
        this.fixedConfig = config;
        this.settings = settings;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock is required");
        if (maxCases < 1 || maxCases > ManifestFormat.MAX_CASES) {
            throw new IllegalArgumentException("maxCases out of range: " + maxCases);
        }
        this.maxCases = maxCases;
        this.catalog = new CaseCatalog(maxCases);
        this.finishedPlan = finishedPlan;
    }

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        synchronized (lock) {
            Config fixed = fixedConfig;
            String rawManifest = fixed != null
                    ? fixed.manifestOut()
                    : Config.setting(settings, PROP_MANIFEST_OUT, ENV_MANIFEST_OUT);
            String rawResults = fixed != null
                    ? fixed.resultsOut()
                    : Config.setting(settings, PROP_RESULTS_OUT, ENV_RESULTS_OUT);
            FinishedPlan previous = finishedPlan.getAndSet(null);
            if (rawManifest == null && rawResults == null) {
                activeConfig = null;
                fatalError = null;
                lastManifestOut = null;
                lastResultsOut = null;
                keyBuilder = null;
                currentPlan = null;
                return;
            }
            boolean outputsChanged = !Objects.equals(rawManifest, lastManifestOut)
                    || !Objects.equals(rawResults, lastResultsOut);
            if (outputsChanged) {
                if (previous != null && Objects.equals(rawManifest, previous.manifestOut())
                        && Objects.equals(rawResults, previous.resultsOut())) {
                    catalog = previous.catalog();
                    foldsByRef = previous.foldsByRef();
                    containerErrors = previous.containerErrors();
                    fatalError = previous.fatalError();
                } else {
                    clearRecordsLocked();
                    fatalError = null;
                    clearStaleOutputs(rawManifest, rawResults);
                }
            }
            lastManifestOut = rawManifest;
            lastResultsOut = rawResults;

            Config resolved;
            try {
                resolved = fixed != null ? fixed : Config.from(settings);
            } catch (RuntimeException invalidConfig) {
                recordFatalLocked(invalidConfig, rawManifest, rawResults);
                throw invalidConfig;
            }
            TestKindMap kinds;
            try {
                kinds = TestKindMap.load(resolved.projectRoot());
            } catch (RuntimeException noKindMap) {
                recordFatalLocked(noKindMap, rawManifest, rawResults);
                throw noKindMap;
            }
            JUnitKeyBuilder builder = new JUnitKeyBuilder(resolved.projectRoot(), resolved.sourceRoots(), kinds);
            keyBuilder = builder;
            currentPlan = testPlan;
            recordedIdsInCurrentPlan.clear();
            startNanosByUniqueId.clear();
            activeConfig = resolved;

            try {
                for (TestIdentifier root : testPlan.getRoots()) {
                    for (TestIdentifier id : JUnitKeyBuilder.caseIdentifiers(testPlan, root)) {
                        catalog.register(builder, id, testPlan, resolved.framework());
                    }
                }
            } catch (RuntimeException failed) {
                recordFatalLocked(failed, resolved.manifestOut(), resolved.resultsOut());
                throw failed;
            }
        }
    }

    @Override
    public void dynamicTestRegistered(TestIdentifier testIdentifier) {
        synchronized (lock) {
            Config config = activeConfig;
            JUnitKeyBuilder builder = keyBuilder;
            TestPlan plan = currentPlan;
            if (config == null || fatalError != null || builder == null || plan == null) {
                return;
            }
            if (testIdentifier.isTest()) {
                try {
                    catalog.register(builder, testIdentifier, plan, config.framework());
                } catch (RuntimeException failed) {
                    recordFatalLocked(failed, config.manifestOut(), config.resultsOut());
                    throw failed;
                }
            }
        }
    }

    @Override
    public void executionStarted(TestIdentifier testIdentifier) {
        if (activeConfig == null || fatalError != null) {
            return;
        }
        if (testIdentifier.isTest()) {
            startNanosByUniqueId.put(testIdentifier.getUniqueId(), nanoClock.getAsLong());
        }
    }

    @Override
    public void executionSkipped(TestIdentifier testIdentifier, String reason) {
        synchronized (lock) {
            Config config = activeConfig;
            JUnitKeyBuilder builder = keyBuilder;
            TestPlan plan = currentPlan;
            if (config == null || fatalError != null || builder == null || plan == null) {
                return;
            }
            try {
                recordSkipLocked(config, builder, plan, testIdentifier, reason);
            } catch (RuntimeException failed) {
                recordFatalLocked(failed, config.manifestOut(), config.resultsOut());
                throw failed;
            }
        }
    }

    /** Records a skip for every test at and below {@code skipped} that has no result of its own in this plan. */
    private void recordSkipLocked(Config config, JUnitKeyBuilder builder, TestPlan plan, TestIdentifier skipped,
            @Nullable String reason) {
        for (TestIdentifier id : JUnitKeyBuilder.caseIdentifiers(plan, skipped)) {
            String testRef = catalog.register(builder, id, plan, config.framework());
            if (!recordedIdsInCurrentPlan.contains(id.getUniqueId())) {
                recordAttemptLocked(builder, plan, id, testRef, ManifestFormat.Outcome.SKIP, null, reason);
            }
        }
    }

    @Override
    public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
        Long durationMs = elapsedMillis(testIdentifier);
        synchronized (lock) {
            Config config = activeConfig;
            JUnitKeyBuilder builder = keyBuilder;
            TestPlan plan = currentPlan;
            if (config == null || fatalError != null || builder == null || plan == null) {
                return;
            }
            try {
                if (testIdentifier.isTest()) {
                    recordFinishedTestLocked(config, builder, plan, testIdentifier, testExecutionResult, durationMs);
                } else {
                    recordFinishedContainerLocked(config, builder, plan, testIdentifier, testExecutionResult);
                }
            } catch (RuntimeException failed) {
                recordFatalLocked(failed, config.manifestOut(), config.resultsOut());
                throw failed;
            }
        }
    }

    private @Nullable Long elapsedMillis(TestIdentifier testIdentifier) {
        if (!testIdentifier.isTest()) {
            return null;
        }
        Long startedAt = startNanosByUniqueId.remove(testIdentifier.getUniqueId());
        if (startedAt == null) {
            return null;
        }
        long elapsedNanos = nanoClock.getAsLong() - startedAt;
        return elapsedNanos <= 0L ? 0L : elapsedNanos / 1_000_000L;
    }

    private void recordFinishedTestLocked(Config config, JUnitKeyBuilder builder, TestPlan plan,
            TestIdentifier id, TestExecutionResult result, @Nullable Long durationMs) {
        String testRef = catalog.register(builder, id, plan, config.framework());
        ManifestFormat.Outcome outcome = mapOutcome(result);
        String message = outcome == ManifestFormat.Outcome.PASS
                ? null
                : extractMessage(result.getThrowable().orElse(null));
        recordAttemptLocked(builder, plan, id, testRef, outcome, durationMs, message);
    }

    private void recordFinishedContainerLocked(Config config, JUnitKeyBuilder builder, TestPlan plan,
            TestIdentifier container, TestExecutionResult result) {
        switch (result.getStatus()) {
            case SUCCESSFUL -> recordRecoveredContainerLocked(container);
            case ABORTED -> recordSkipLocked(config, builder, plan, container,
                    extractMessage(result.getThrowable().orElse(null)));
            case FAILED -> recordContainerErrorLocked(config, builder, plan, container,
                    extractMessage(result.getThrowable().orElse(null)));
        }
    }

    /**
     * Records the error of a container for every {@code test_ref} it holds, so that no result hides it. A test without a
     * result in this plan gets the error as its own; whether it has one is a matter of that test, never of its
     * {@code test_ref}. When all tests of a {@code test_ref} have results (the container failed after them, as in an
     * {@code @AfterAll} method, or between two dynamic tests), the error goes to a bucket of the container beside them. A
     * test that is disabled in the source and has its skip already stays skipped.
     */
    private void recordContainerErrorLocked(Config config, JUnitKeyBuilder builder, TestPlan plan,
            TestIdentifier container, @Nullable String message) {
        Set<String> reported = new HashSet<>();
        Set<String> finished = new LinkedHashSet<>();
        for (TestIdentifier id : JUnitKeyBuilder.caseIdentifiers(plan, container)) {
            String testRef = catalog.register(builder, id, plan, config.framework());
            if (!recordedIdsInCurrentPlan.contains(id.getUniqueId())) {
                recordAttemptLocked(builder, plan, id, testRef, ManifestFormat.Outcome.ERROR, null, message);
                reported.add(testRef);
                if (id.equals(container)) {
                    rememberContainerErrorLocked(container, testRef, builder.invocationBucket(id, plan));
                }
            } else if (!builder.isDisabledInSource(id, plan)) {
                finished.add(testRef);
            }
        }
        if (JUnitKeyBuilder.belongsToMethod(container, plan)) {
            finished.add(catalog.register(builder, container, plan, config.framework()));
        }
        finished.removeAll(reported);
        for (String testRef : finished) {
            String bucket = "container:" + container.getUniqueId();
            foldLocked(testRef).addInvocationAttempt(bucket, ManifestFormat.Outcome.ERROR, null, message);
            rememberContainerErrorLocked(container, testRef, bucket);
        }
    }

    private void rememberContainerErrorLocked(TestIdentifier container, String testRef, String bucket) {
        containerErrors.computeIfAbsent(container.getUniqueId(), _ -> new LinkedHashSet<>())
                .add(new ContainerError(testRef, bucket));
    }

    /** A container that failed in an earlier plan and succeeds now passed on a retry, as a test does. */
    private void recordRecoveredContainerLocked(TestIdentifier container) {
        Set<ContainerError> errors = containerErrors.remove(container.getUniqueId());
        if (errors != null) {
            for (ContainerError error : errors) {
                foldLocked(error.testRef()).addInvocationAttempt(error.bucket(), ManifestFormat.Outcome.PASS, null, null);
            }
        }
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        synchronized (lock) {
            Config configToWrite = activeConfig;
            if (fatalError == null && configToWrite == null) {
                return;
            }
            List<String> manifestLines = null;
            List<String> resultLines = null;
            if (fatalError == null && configToWrite != null) {
                try {
                    manifestLines = configToWrite.manifestOut() == null ? null : manifestLinesLocked(configToWrite);
                    resultLines = configToWrite.resultsOut() == null ? null : resultLinesLocked(configToWrite);
                } catch (RuntimeException failed) {
                    recordFatalLocked(failed, configToWrite.manifestOut(), configToWrite.resultsOut());
                }
            }
            currentPlan = null;
            recordedIdsInCurrentPlan.clear();
            startNanosByUniqueId.clear();
            RuntimeException recordedFatal = fatalError;
            if (recordedFatal != null) {
                clearRecordsLocked();
            }
            finishedPlan.set(new FinishedPlan(lastManifestOut, lastResultsOut, catalog, foldsByRef, containerErrors,
                    recordedFatal));
            if (recordedFatal != null) {
                activeConfig = null;
                clearOutputsOnFatal(recordedFatal, lastManifestOut, lastResultsOut);
                System.err.println("[veridger-junit5-adapter] FATAL: " + recordedFatal.getMessage()
                        + " (NDJSON outputs were cleared to prevent stale or partial results)");
                throw recordedFatal;
            }
            if (configToWrite != null) {
                writeOutputs(configToWrite, manifestLines, resultLines);
            }
        }
    }

    private List<String> manifestLinesLocked(Config config) {
        List<ManifestFormat.CaseEntry> cases = catalog.cases();
        List<String> lines = new ArrayList<>(cases.size() + 1);
        lines.add(ManifestFormat.formatHeader(config.toolName(), config.toolVersion()));
        for (ManifestFormat.CaseEntry entry : cases) {
            lines.add(ManifestFormat.formatCase(entry));
        }
        return lines;
    }

    private List<String> resultLinesLocked(Config config) {
        List<String> lines = new ArrayList<>(foldsByRef.size() + 1);
        lines.add(ManifestFormat.formatHeader(config.toolName(), config.toolVersion()));
        for (ManifestFormat.ResultFold fold : foldsByRef.values()) {
            lines.add(ManifestFormat.formatResult(fold.toResult()));
        }
        return lines;
    }

    private static void writeOutputs(Config configToWrite, @Nullable List<String> manifestLines,
            @Nullable List<String> resultLines) {
        try {
            String manifestOut = configToWrite.manifestOut();
            if (manifestLines != null && manifestOut != null) {
                SafeFileWriter.writeLinesAtomically(manifestOut, manifestLines);
            }
            String resultsOut = configToWrite.resultsOut();
            if (resultLines != null && resultsOut != null) {
                SafeFileWriter.writeLinesAtomically(resultsOut, resultLines);
            }
        } catch (IOException failed) {
            clearOutputsAttachingSuppressed(failed, configToWrite.manifestOut(), configToWrite.resultsOut());
            System.err.println("[veridger-junit5-adapter] FATAL: failed to write NDJSON output: "
                    + failed.getMessage());
            throw new UncheckedIOException("failed to write Veridger NDJSON output", failed);
        }
    }

    private void recordFatalLocked(RuntimeException err, @Nullable String manifestOut, @Nullable String resultsOut) {
        if (fatalError == null) {
            fatalError = err;
        }
        clearRecordsLocked();
        activeConfig = null;
        clearOutputsOnFatal(err, manifestOut, resultsOut);
        System.err.println("[veridger-junit5-adapter] FATAL: " + err.getMessage());
    }

    /**
     * Clears the outputs of an earlier run before a test plan writes new ones. An output that cannot be cleared is
     * reported and left to the plan: its write replaces the file, and a plan that fails clears it again.
     */
    private static void clearStaleOutputs(@Nullable String manifestOut, @Nullable String resultsOut) {
        for (String path : new @Nullable String[] { manifestOut, resultsOut }) {
            try {
                SafeFileWriter.clearStaleOutput(path);
            } catch (IOException cleanupFailed) {
                System.err.println("[veridger-junit5-adapter] WARN: failed to clear stale output "
                        + path + ": " + cleanupFailed.getMessage());
            }
        }
    }

    /** Clears the outputs after a fatal adapter error; an output that cannot be cleared is attached to {@code fatal}. */
    private static void clearOutputsOnFatal(RuntimeException fatal, @Nullable String manifestOut,
            @Nullable String resultsOut) {
        for (String path : new @Nullable String[] { manifestOut, resultsOut }) {
            try {
                SafeFileWriter.clearStaleOutput(path);
            } catch (IOException cleanupFailed) {
                fatal.addSuppressed(cleanupFailed);
                System.err.println("[veridger-junit5-adapter] FATAL: failed to clear output " + path + ": "
                        + cleanupFailed.getMessage());
            }
        }
    }

    private static void clearOutputsAttachingSuppressed(IOException primary, @Nullable String manifestOut,
            @Nullable String resultsOut) {
        for (String path : new @Nullable String[] { manifestOut, resultsOut }) {
            try {
                SafeFileWriter.clearStaleOutput(path);
            } catch (IOException cleanupFailed) {
                primary.addSuppressed(cleanupFailed);
            }
        }
    }

    private void clearRecordsLocked() {
        catalog = new CaseCatalog(maxCases);
        foldsByRef = new LinkedHashMap<>();
        containerErrors = new HashMap<>();
    }

    private void recordAttemptLocked(JUnitKeyBuilder builder, TestPlan plan, TestIdentifier id, String testRef,
            ManifestFormat.Outcome outcome, @Nullable Long durationMs, @Nullable String message) {
        foldLocked(testRef).addInvocationAttempt(builder.invocationBucket(id, plan), outcome, durationMs, message);
        recordedIdsInCurrentPlan.add(id.getUniqueId());
    }

    private ManifestFormat.ResultFold foldLocked(String testRef) {
        ManifestFormat.ResultFold fold = foldsByRef.get(testRef);
        if (fold == null) {
            if (foldsByRef.size() >= maxCases) {
                throw new IllegalStateException("test result count exceeds limit " + maxCases);
            }
            fold = new ManifestFormat.ResultFold(testRef);
            foldsByRef.put(testRef, fold);
        }
        return fold;
    }

    private static ManifestFormat.Outcome mapOutcome(TestExecutionResult result) {
        switch (result.getStatus()) {
            case SUCCESSFUL:
                return ManifestFormat.Outcome.PASS;
            case ABORTED:
                return ManifestFormat.Outcome.SKIP;
            case FAILED:
            default:
                Throwable thrown = result.getThrowable().orElse(null);
                if (thrown == null || thrown instanceof AssertionError) {
                    return ManifestFormat.Outcome.FAIL;
                }
                return ManifestFormat.Outcome.ERROR;
        }
    }

    private static @Nullable String extractMessage(@Nullable Throwable throwable) {
        if (throwable == null) {
            return null;
        }
        String sanitized = ManifestFormat.sanitizeMessage(throwable.getMessage());
        if (sanitized != null) {
            return sanitized;
        }
        return throwable.getClass().getSimpleName();
    }
}
