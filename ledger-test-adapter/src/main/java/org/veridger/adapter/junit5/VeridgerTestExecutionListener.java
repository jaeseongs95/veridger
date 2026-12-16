// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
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

    public static final String PROP_DEFAULT_KIND = "veridger.defaultKind";
    public static final String PROP_DEFAULT_KIND_ALT = "veridger.default.kind";
    public static final String ENV_DEFAULT_KIND = "VERIDGER_DEFAULT_KIND";

    public static final String PROP_TOOL_NAME = "veridger.tool.name";
    public static final String ENV_TOOL_NAME = "VERIDGER_TOOL_NAME";

    public static final String PROP_TOOL_VERSION = "veridger.tool.version";
    public static final String ENV_TOOL_VERSION = "VERIDGER_TOOL_VERSION";

    public static final String PROP_SOURCE_ROOTS = "veridger.source.roots";
    public static final String ENV_SOURCE_ROOTS = "VERIDGER_SOURCE_ROOTS";

    public static final String DEFAULT_FRAMEWORK = "junit5";
    public static final String DEFAULT_TOOL_NAME = "veridger-junit5-adapter";

    /** Immutable configuration for one listener session. */
    public static final class Config {
        private final String manifestOut;
        private final String resultsOut;
        private final Path projectRoot;
        private final String framework;
        private final String defaultKind;
        private final String toolName;
        private final String toolVersion;
        private final List<String> sourceRoots;

        public Config(String manifestOut, String resultsOut, Path projectRoot, String framework,
                String toolName, String toolVersion, List<String> sourceRoots) {
            this(manifestOut, resultsOut, projectRoot, framework, toolName, toolVersion, sourceRoots,
                    ManifestFormat.DEFAULT_CASE_KIND);
        }

        public Config(String manifestOut, String resultsOut, Path projectRoot, String framework,
                String toolName, String toolVersion, List<String> sourceRoots, String defaultKind) {
            this.manifestOut = blankToNull(manifestOut);
            this.resultsOut = blankToNull(resultsOut);
            this.projectRoot = projectRoot == null ? Path.of("").toAbsolutePath().normalize()
                    : projectRoot.toAbsolutePath().normalize();
            String fw = blankToNull(framework);
            this.framework = ManifestFormat.sanitizeFramework(fw == null ? DEFAULT_FRAMEWORK : fw);
            this.defaultKind = ManifestFormat.normalizeCaseKind(defaultKind);
            String tool = blankToNull(toolName);
            this.toolName = tool == null ? DEFAULT_TOOL_NAME : tool;
            String ver = blankToNull(toolVersion);
            this.toolVersion = ver == null ? ManifestFormat.DEFAULT_TOOL_VERSION : ver;
            this.sourceRoots = sourceRoots == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(sourceRoots));
        }

        public static Config fromEnvironment() {
            String manifest = setting(PROP_MANIFEST_OUT, ENV_MANIFEST_OUT);
            String results = setting(PROP_RESULTS_OUT, ENV_RESULTS_OUT);
            String root = setting(PROP_PROJECT_ROOT, ENV_PROJECT_ROOT);
            String framework = setting(PROP_FRAMEWORK, ENV_FRAMEWORK);
            String defaultKind = resolveDefaultKindFromEnvironment();
            String tool = setting(PROP_TOOL_NAME, ENV_TOOL_NAME);
            String version = setting(PROP_TOOL_VERSION, ENV_TOOL_VERSION);
            String roots = setting(PROP_SOURCE_ROOTS, ENV_SOURCE_ROOTS);
            Path rootPath = root == null ? Path.of("").toAbsolutePath().normalize() : Path.of(root);
            return new Config(manifest, results, rootPath, framework, tool, version,
                    JUnitKeyBuilder.parseSourceRoots(roots), defaultKind);
        }

        static String resolveDefaultKindFromEnvironment() {
            String primary = blankToNull(System.getProperty(PROP_DEFAULT_KIND));
            if (primary != null) {
                return ManifestFormat.normalizeCaseKind(primary);
            }
            String alt = blankToNull(System.getProperty(PROP_DEFAULT_KIND_ALT));
            if (alt != null) {
                return ManifestFormat.normalizeCaseKind(alt);
            }
            return ManifestFormat.normalizeCaseKind(blankToNull(System.getenv(ENV_DEFAULT_KIND)));
        }

        public boolean enabled() {
            return manifestOut != null || resultsOut != null;
        }

        public String manifestOut() {
            return manifestOut;
        }

        public String resultsOut() {
            return resultsOut;
        }

        public Path projectRoot() {
            return projectRoot;
        }

        public String framework() {
            return framework;
        }

        public String defaultKind() {
            return defaultKind;
        }

        public String toolName() {
            return toolName;
        }

        public String toolVersion() {
            return toolVersion;
        }

        public List<String> sourceRoots() {
            return sourceRoots;
        }

        boolean sameOutputs(Config other) {
            return other != null
                    && Objects.equals(manifestOut, other.manifestOut)
                    && Objects.equals(resultsOut, other.resultsOut);
        }

        private static String setting(String property, String envVar) {
            String value = blankToNull(System.getProperty(property));
            return value != null ? value : blankToNull(System.getenv(envVar));
        }

        private static String blankToNull(String raw) {
            if (raw == null) {
                return null;
            }
            String trimmed = raw.strip();
            return trimmed.isEmpty() ? null : trimmed;
        }
    }

    private final Config fixedConfig;
    private final LongSupplier nanoClock;
    private final int maxCases;
    private final Object lock = new Object();
    private final Map<String, Long> startNanosByUniqueId = new ConcurrentHashMap<>();
    private final Map<String, ManifestFormat.CaseEntry> casesByRef = new LinkedHashMap<>();
    private final Map<String, ManifestFormat.ResultFold> foldsByRef = new LinkedHashMap<>();
    private final Set<String> recordedRefsInCurrentPlan = new HashSet<>();

    private volatile Config activeConfig;
    private volatile RuntimeException fatalError;
    private String lastManifestOut;
    private String lastResultsOut;
    private JUnitKeyBuilder keyBuilder;
    private TestPlan currentPlan;

    /** Default no-arg constructor for {@link java.util.ServiceLoader}. */
    public VeridgerTestExecutionListener() {
        this(null, System::nanoTime, ManifestFormat.MAX_CASES);
    }

    /** Constructor with explicit configuration and deterministic clock for testing. */
    public VeridgerTestExecutionListener(Config config, LongSupplier nanoClock) {
        this(config, nanoClock, ManifestFormat.MAX_CASES);
    }

    VeridgerTestExecutionListener(Config config, LongSupplier nanoClock, int maxCases) {
        this.fixedConfig = config;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock is required");
        if (maxCases < 1 || maxCases > ManifestFormat.MAX_CASES) {
            throw new IllegalArgumentException("maxCases out of range: " + maxCases);
        }
        this.maxCases = maxCases;
    }

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        synchronized (lock) {
            String rawManifest = fixedConfig != null
                    ? fixedConfig.manifestOut()
                    : Config.setting(PROP_MANIFEST_OUT, ENV_MANIFEST_OUT);
            String rawResults = fixedConfig != null
                    ? fixedConfig.resultsOut()
                    : Config.setting(PROP_RESULTS_OUT, ENV_RESULTS_OUT);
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
                clearOutputsQuietly(rawManifest, rawResults);
            }
            lastManifestOut = rawManifest;
            lastResultsOut = rawResults;

            Config resolved;
            try {
                resolved = fixedConfig != null ? fixedConfig : Config.fromEnvironment();
            } catch (RuntimeException invalidConfig) {
                recordFatalLocked(invalidConfig, rawManifest, rawResults);
                throw invalidConfig;
            }
            if (!resolved.enabled()) {
                activeConfig = null;
                keyBuilder = null;
                currentPlan = null;
                return;
            }
            if (!resolved.sameOutputs(activeConfig)) {
                casesByRef.clear();
                foldsByRef.clear();
            }
            keyBuilder = new JUnitKeyBuilder(resolved.projectRoot(), resolved.sourceRoots());
            currentPlan = testPlan;
            recordedRefsInCurrentPlan.clear();
            startNanosByUniqueId.clear();
            activeConfig = resolved;

            try {
                for (TestIdentifier root : testPlan.getRoots()) {
                    for (TestIdentifier descendant : testPlan.getDescendants(root)) {
                        if (descendant.isTest()) {
                            registerCaseLocked(descendant, keyBuilder.isDisabledInSource(descendant, testPlan));
                        } else if (descendant.isContainer() && hasMethodSource(descendant)
                                && testDescendantsOf(descendant).isEmpty()) {
                            registerCaseLocked(descendant, keyBuilder.isDisabledInSource(descendant, testPlan));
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
            if (activeConfig == null || fatalError != null) {
                return;
            }
            if (testIdentifier.isTest()) {
                try {
                    registerCaseLocked(testIdentifier, keyBuilder.isDisabledInSource(testIdentifier, currentPlan));
                } catch (RuntimeException failed) {
                    recordFatalLocked(failed, activeConfig.manifestOut(), activeConfig.resultsOut());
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
            startNanosByUniqueId.put(testIdentifier.getUniqueId(), Long.valueOf(nanoClock.getAsLong()));
        }
    }

    @Override
    public void executionSkipped(TestIdentifier testIdentifier, String reason) {
        synchronized (lock) {
            if (activeConfig == null || fatalError != null) {
                return;
            }
            try {
                if (testIdentifier.isTest()) {
                    boolean disabled = keyBuilder.isDisabledInSource(testIdentifier, currentPlan);
                    String testRef = registerCaseLocked(testIdentifier, disabled);
                    recordAttemptLocked(testRef, keyBuilder.invocationBucket(testIdentifier),
                            ManifestFormat.Outcome.SKIP, null, reason);
                    return;
                }
                if (testIdentifier.isContainer() && currentPlan != null) {
                    recordSkippedContainerLocked(testIdentifier, reason);
                }
            } catch (RuntimeException failed) {
                recordFatalLocked(failed, activeConfig.manifestOut(), activeConfig.resultsOut());
                throw failed;
            }
        }
    }

    private void recordSkippedContainerLocked(TestIdentifier container, String reason) {
        boolean containerDisabled = keyBuilder.isDisabledInSource(container, currentPlan);
        List<TestIdentifier> testDescendants = testDescendantsOf(container);
        if (!testDescendants.isEmpty()) {
            for (TestIdentifier desc : testDescendants) {
                boolean disabled = containerDisabled || keyBuilder.isDisabledInSource(desc, currentPlan);
                recordIfUnrecordedLocked(desc, disabled, ManifestFormat.Outcome.SKIP, reason);
            }
        } else if (hasMethodSource(container)) {
            recordIfUnrecordedLocked(container, containerDisabled, ManifestFormat.Outcome.SKIP, reason);
        }
    }

    @Override
    public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
        Long durationMs = elapsedMillis(testIdentifier);
        synchronized (lock) {
            if (activeConfig == null || fatalError != null) {
                return;
            }
            try {
                if (testIdentifier.isTest()) {
                    recordFinishedTestLocked(testIdentifier, testExecutionResult, durationMs);
                } else if (testIdentifier.isContainer() && currentPlan != null
                        && testExecutionResult.getStatus() != TestExecutionResult.Status.SUCCESSFUL) {
                    recordFailedContainerLocked(testIdentifier, testExecutionResult);
                }
            } catch (RuntimeException failed) {
                recordFatalLocked(failed, activeConfig.manifestOut(), activeConfig.resultsOut());
                throw failed;
            }
        }
    }

    private Long elapsedMillis(TestIdentifier testIdentifier) {
        if (!testIdentifier.isTest()) {
            return null;
        }
        Long startedAt = startNanosByUniqueId.remove(testIdentifier.getUniqueId());
        if (startedAt == null) {
            return null;
        }
        long elapsedNanos = nanoClock.getAsLong() - startedAt.longValue();
        return Long.valueOf(elapsedNanos <= 0L ? 0L : elapsedNanos / 1_000_000L);
    }

    private void recordFinishedTestLocked(TestIdentifier id, TestExecutionResult result, Long durationMs) {
        boolean disabled = keyBuilder.isDisabledInSource(id, currentPlan);
        String testRef = registerCaseLocked(id, disabled);
        ManifestFormat.Outcome outcome = mapOutcome(result);
        String message = outcome == ManifestFormat.Outcome.PASS
                ? null
                : extractMessage(result.getThrowable().orElse(null));
        recordAttemptLocked(testRef, keyBuilder.invocationBucket(id), outcome, durationMs, message);
    }

    private void recordFailedContainerLocked(TestIdentifier container, TestExecutionResult result) {
        ManifestFormat.Outcome fallbackOutcome = result.getStatus() == TestExecutionResult.Status.ABORTED
                ? ManifestFormat.Outcome.SKIP
                : ManifestFormat.Outcome.ERROR;
        String message = extractMessage(result.getThrowable().orElse(null));
        List<TestIdentifier> descendants = testDescendantsOf(container);
        if (!descendants.isEmpty()) {
            for (TestIdentifier desc : descendants) {
                recordIfUnrecordedLocked(desc, keyBuilder.isDisabledInSource(desc, currentPlan), fallbackOutcome, message);
            }
        } else if (hasMethodSource(container)) {
            recordIfUnrecordedLocked(container, keyBuilder.isDisabledInSource(container, currentPlan), fallbackOutcome, message);
        }
    }

    private void recordIfUnrecordedLocked(TestIdentifier id, boolean disabled, ManifestFormat.Outcome outcome,
            String message) {
        String testRef = registerCaseLocked(id, disabled);
        if (!recordedRefsInCurrentPlan.contains(testRef)) {
            recordAttemptLocked(testRef, keyBuilder.invocationBucket(id), outcome, null, message);
        }
    }

    private List<TestIdentifier> testDescendantsOf(TestIdentifier container) {
        List<TestIdentifier> list = new ArrayList<>();
        for (TestIdentifier desc : currentPlan.getDescendants(container)) {
            if (desc.isTest()) {
                list.add(desc);
            }
        }
        return list;
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        Config configToWrite;
        RuntimeException recordedFatal;
        String failedManifestOut;
        String failedResultsOut;
        List<String> manifestLines = null;
        List<String> resultLines = null;
        synchronized (lock) {
            recordedFatal = fatalError;
            failedManifestOut = lastManifestOut;
            failedResultsOut = lastResultsOut;
            if (recordedFatal != null) {
                casesByRef.clear();
                foldsByRef.clear();
                currentPlan = null;
                recordedRefsInCurrentPlan.clear();
                startNanosByUniqueId.clear();
                activeConfig = null;
            } else if (activeConfig == null) {
                return;
            } else {
                configToWrite = activeConfig;
                String header = ManifestFormat.formatHeader(configToWrite.toolName(), configToWrite.toolVersion());
                if (configToWrite.manifestOut() != null) {
                    manifestLines = new ArrayList<>(casesByRef.size() + 1);
                    manifestLines.add(header);
                    for (ManifestFormat.CaseEntry entry : casesByRef.values()) {
                        manifestLines.add(ManifestFormat.formatCase(entry));
                    }
                }
                if (configToWrite.resultsOut() != null) {
                    resultLines = new ArrayList<>(foldsByRef.size() + 1);
                    resultLines.add(header);
                    for (ManifestFormat.ResultFold fold : foldsByRef.values()) {
                        resultLines.add(ManifestFormat.formatResult(fold.toResult()));
                    }
                }
                currentPlan = null;
                recordedRefsInCurrentPlan.clear();
                startNanosByUniqueId.clear();
                // fall through to write
                returnWriteOutputs(configToWrite, manifestLines, resultLines);
                return;
            }
        }
        clearOutputsQuietly(failedManifestOut, failedResultsOut);
        System.err.println("[veridger-junit5-adapter] FATAL: " + recordedFatal.getMessage()
                + " (NDJSON outputs were cleared to prevent stale or partial results)");
        throw recordedFatal;
    }

    private void returnWriteOutputs(Config configToWrite, List<String> manifestLines, List<String> resultLines) {
        try {
            if (manifestLines != null) {
                SafeFileWriter.writeLinesAtomically(configToWrite.manifestOut(), manifestLines);
            }
            if (resultLines != null) {
                SafeFileWriter.writeLinesAtomically(configToWrite.resultsOut(), resultLines);
            }
        } catch (IOException failed) {
            clearOutputsAttachingSuppressed(failed, configToWrite.manifestOut(), configToWrite.resultsOut());
            System.err.println("[veridger-junit5-adapter] FATAL: failed to write NDJSON output: "
                    + failed.getMessage());
            throw new UncheckedIOException("failed to write Veridger NDJSON output", failed);
        }
    }

    private void recordFatalLocked(RuntimeException err, String manifestOut, String resultsOut) {
        if (fatalError == null) {
            fatalError = err;
        }
        casesByRef.clear();
        foldsByRef.clear();
        activeConfig = null;
        clearOutputsQuietly(manifestOut, resultsOut);
        System.err.println("[veridger-junit5-adapter] FATAL: " + err.getMessage());
    }

    private static void clearOutputsQuietly(String manifestOut, String resultsOut) {
        for (String path : new String[] { manifestOut, resultsOut }) {
            if (path == null || path.isBlank()) {
                continue;
            }
            try {
                SafeFileWriter.deletePlainFileIfExists(path);
            } catch (IOException cleanupFailed) {
                System.err.println("[veridger-junit5-adapter] WARN: failed to clear stale output "
                        + path + ": " + cleanupFailed.getMessage());
            }
        }
    }

    private static void clearOutputsAttachingSuppressed(IOException primary, String manifestOut, String resultsOut) {
        for (String path : new String[] { manifestOut, resultsOut }) {
            if (path == null || path.isBlank()) {
                continue;
            }
            try {
                SafeFileWriter.deletePlainFileIfExists(path);
            } catch (IOException cleanupFailed) {
                primary.addSuppressed(cleanupFailed);
            }
        }
    }

    private String registerCaseLocked(TestIdentifier identifier, boolean disabled) {
        String testRef = keyBuilder.keyOf(identifier);
        ManifestFormat.CaseEntry existing = casesByRef.get(testRef);
        if (existing == null) {
            if (casesByRef.size() >= maxCases) {
                throw new IllegalStateException("test case count exceeds limit " + maxCases);
            }
            ManifestFormat.CaseEntry entry = keyBuilder.buildCaseEntry(
                    identifier, currentPlan, activeConfig.framework(), activeConfig.defaultKind(), disabled);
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

    private void recordAttemptLocked(String testRef, String invocationBucket, ManifestFormat.Outcome outcome,
            Long durationMs, String message) {
        ManifestFormat.ResultFold fold = foldsByRef.get(testRef);
        if (fold == null) {
            if (foldsByRef.size() >= maxCases) {
                throw new IllegalStateException("test result count exceeds limit " + maxCases);
            }
            fold = new ManifestFormat.ResultFold(testRef);
            foldsByRef.put(testRef, fold);
        }
        fold.addInvocationAttempt(invocationBucket, outcome, durationMs, message);
        recordedRefsInCurrentPlan.add(testRef);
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

    private static String extractMessage(Throwable throwable) {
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
