// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.MethodSource;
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
 * within the same JVM (for example Surefire {@code rerunFailingTestsCount} or Gradle test-retry).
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

        boolean sameOutputs(@Nullable Config other) {
            return other != null
                    && Objects.equals(manifestOut, other.manifestOut)
                    && Objects.equals(resultsOut, other.resultsOut);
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
    private final Map<String, Long> startNanosByUniqueId = new ConcurrentHashMap<>();
    private final Map<String, ManifestFormat.CaseEntry> casesByRef = new LinkedHashMap<>();
    private final Map<String, ManifestFormat.ResultFold> foldsByRef = new LinkedHashMap<>();
    /** The unique ids of the tests that have a result in the current test plan. */
    private final Set<String> recordedIdsInCurrentPlan = new HashSet<>();

    private volatile @Nullable Config activeConfig;
    private volatile @Nullable RuntimeException fatalError;
    private @Nullable String lastManifestOut;
    private @Nullable String lastResultsOut;
    private @Nullable JUnitKeyBuilder keyBuilder;
    private @Nullable TestPlan currentPlan;

    /** Default no-arg constructor for {@link java.util.ServiceLoader}: the settings are the system properties and the environment. */
    public VeridgerTestExecutionListener() {
        this(null, Settings.SYSTEM, System::nanoTime, ManifestFormat.MAX_CASES);
    }

    /** Constructor with explicit configuration and deterministic clock for testing. */
    public VeridgerTestExecutionListener(Config config, LongSupplier nanoClock) {
        this(config, Settings.SYSTEM, nanoClock, ManifestFormat.MAX_CASES);
    }

    VeridgerTestExecutionListener(Config config, LongSupplier nanoClock, int maxCases) {
        this(Objects.requireNonNull(config, "config is required"), Settings.SYSTEM, nanoClock, maxCases);
    }

    /** A listener that reads {@code settings} at the start of each test plan, as the default one reads the JVM. */
    VeridgerTestExecutionListener(Settings settings, LongSupplier nanoClock, int maxCases) {
        this(null, Objects.requireNonNull(settings, "settings are required"), nanoClock, maxCases);
    }

    private VeridgerTestExecutionListener(@Nullable Config config, Settings settings, LongSupplier nanoClock, int maxCases) {
        this.fixedConfig = config;
        this.settings = settings;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock is required");
        if (maxCases < 1 || maxCases > ManifestFormat.MAX_CASES) {
            throw new IllegalArgumentException("maxCases out of range: " + maxCases);
        }
        this.maxCases = maxCases;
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
                casesByRef.clear();
                foldsByRef.clear();
                fatalError = null;
                clearStaleOutputs(rawManifest, rawResults);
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
            if (!resolved.sameOutputs(activeConfig)) {
                casesByRef.clear();
                foldsByRef.clear();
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
                    for (TestIdentifier descendant : testPlan.getDescendants(root)) {
                        if (descendant.isTest()) {
                            registerCaseLocked(resolved, builder, testPlan, descendant,
                                    builder.isDisabledInSource(descendant, testPlan));
                        } else if (descendant.isContainer() && hasMethodSource(descendant)
                                && testDescendantsOf(testPlan, descendant).isEmpty()) {
                            registerCaseLocked(resolved, builder, testPlan, descendant,
                                    builder.isDisabledInSource(descendant, testPlan));
                        }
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
                    registerCaseLocked(config, builder, plan, testIdentifier,
                            builder.isDisabledInSource(testIdentifier, plan));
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
                if (testIdentifier.isTest()) {
                    boolean disabled = builder.isDisabledInSource(testIdentifier, plan);
                    String testRef = registerCaseLocked(config, builder, plan, testIdentifier, disabled);
                    recordAttemptLocked(builder, testIdentifier, testRef, ManifestFormat.Outcome.SKIP, null, reason);
                    return;
                }
                if (testIdentifier.isContainer()) {
                    recordSkippedContainerLocked(config, builder, plan, testIdentifier, reason);
                }
            } catch (RuntimeException failed) {
                recordFatalLocked(failed, config.manifestOut(), config.resultsOut());
                throw failed;
            }
        }
    }

    private void recordSkippedContainerLocked(Config config, JUnitKeyBuilder builder, TestPlan plan,
            TestIdentifier container, String reason) {
        boolean containerDisabled = builder.isDisabledInSource(container, plan);
        List<TestIdentifier> testDescendants = testDescendantsOf(plan, container);
        if (!testDescendants.isEmpty()) {
            for (TestIdentifier desc : testDescendants) {
                boolean disabled = containerDisabled || builder.isDisabledInSource(desc, plan);
                recordIfUnrecordedLocked(config, builder, plan, desc, disabled, ManifestFormat.Outcome.SKIP, reason);
            }
        } else if (hasMethodSource(container)) {
            recordIfUnrecordedLocked(config, builder, plan, container, containerDisabled,
                    ManifestFormat.Outcome.SKIP, reason);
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
                } else if (testIdentifier.isContainer()
                        && testExecutionResult.getStatus() != TestExecutionResult.Status.SUCCESSFUL) {
                    recordFailedContainerLocked(config, builder, plan, testIdentifier, testExecutionResult);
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
        boolean disabled = builder.isDisabledInSource(id, plan);
        String testRef = registerCaseLocked(config, builder, plan, id, disabled);
        ManifestFormat.Outcome outcome = mapOutcome(result);
        String message = outcome == ManifestFormat.Outcome.PASS
                ? null
                : extractMessage(result.getThrowable().orElse(null));
        recordAttemptLocked(builder, id, testRef, outcome, durationMs, message);
    }

    private void recordFailedContainerLocked(Config config, JUnitKeyBuilder builder, TestPlan plan,
            TestIdentifier container, TestExecutionResult result) {
        ManifestFormat.Outcome fallbackOutcome = result.getStatus() == TestExecutionResult.Status.ABORTED
                ? ManifestFormat.Outcome.SKIP
                : ManifestFormat.Outcome.ERROR;
        String message = extractMessage(result.getThrowable().orElse(null));
        List<TestIdentifier> descendants = testDescendantsOf(plan, container);
        if (!descendants.isEmpty()) {
            for (TestIdentifier desc : descendants) {
                recordIfUnrecordedLocked(config, builder, plan, desc,
                        builder.isDisabledInSource(desc, plan), fallbackOutcome, message);
            }
        } else if (hasMethodSource(container)) {
            recordIfUnrecordedLocked(config, builder, plan, container,
                    builder.isDisabledInSource(container, plan), fallbackOutcome, message);
        }
    }

    /**
     * Records the outcome of a container for a test of it that has no result of its own in this plan. Whether a test has
     * one is a matter of that test, never of its {@code test_ref}: a test that never ran gets the outcome of its container
     * even when another test with the same {@code test_ref} passed.
     */
    private void recordIfUnrecordedLocked(Config config, JUnitKeyBuilder builder, TestPlan plan,
            TestIdentifier id, boolean disabled, ManifestFormat.Outcome outcome, @Nullable String message) {
        String testRef = registerCaseLocked(config, builder, plan, id, disabled);
        if (!recordedIdsInCurrentPlan.contains(id.getUniqueId())) {
            recordAttemptLocked(builder, id, testRef, outcome, null, message);
        }
    }

    private static List<TestIdentifier> testDescendantsOf(TestPlan plan, TestIdentifier container) {
        List<TestIdentifier> list = new ArrayList<>();
        for (TestIdentifier desc : plan.getDescendants(container)) {
            if (desc.isTest()) {
                list.add(desc);
            }
        }
        return list;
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
                casesByRef.clear();
                foldsByRef.clear();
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
        List<String> lines = new ArrayList<>(casesByRef.size() + 1);
        lines.add(ManifestFormat.formatHeader(config.toolName(), config.toolVersion()));
        for (ManifestFormat.CaseEntry entry : casesByRef.values()) {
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
        casesByRef.clear();
        foldsByRef.clear();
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

    private String registerCaseLocked(Config config, JUnitKeyBuilder builder, TestPlan plan,
            TestIdentifier identifier, boolean disabled) {
        String testRef = builder.keyOf(identifier);
        ManifestFormat.CaseEntry existing = casesByRef.get(testRef);
        if (existing == null) {
            if (casesByRef.size() >= maxCases) {
                throw new IllegalStateException("test case count exceeds limit " + maxCases);
            }
            ManifestFormat.CaseEntry entry = builder.buildCaseEntry(
                    identifier, plan, config.framework(), disabled);
            casesByRef.put(testRef, entry);
        } else if (disabled && !existing.disabled()) {
            casesByRef.put(testRef, new ManifestFormat.CaseEntry(
                    existing.caseKind(),
                    existing.testRef(),
                    existing.title(),
                    existing.purpose(),
                    existing.preconditions(),
                    existing.steps(),
                    existing.expectedResult(),
                    existing.priority(),
                    existing.framework(),
                    existing.path(),
                    existing.tags(),
                    true));
        }
        return testRef;
    }

    private void recordAttemptLocked(JUnitKeyBuilder builder, TestIdentifier id, String testRef,
            ManifestFormat.Outcome outcome, @Nullable Long durationMs, @Nullable String message) {
        ManifestFormat.ResultFold fold = foldsByRef.get(testRef);
        if (fold == null) {
            if (foldsByRef.size() >= maxCases) {
                throw new IllegalStateException("test result count exceeds limit " + maxCases);
            }
            fold = new ManifestFormat.ResultFold(testRef);
            foldsByRef.put(testRef, fold);
        }
        fold.addInvocationAttempt(builder.invocationBucket(id), outcome, durationMs, message);
        recordedIdsInCurrentPlan.add(id.getUniqueId());
    }

    private static boolean hasMethodSource(TestIdentifier identifier) {
        Optional<?> source = identifier.getSource();
        return source.isPresent() && source.get() instanceof MethodSource;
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
