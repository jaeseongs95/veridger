// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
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
import org.veridger.adapter.junit5.RunResult.Outcome;

/**
 * JUnit Platform {@link TestExecutionListener} that writes the tests of a run ({@code kind="test"}) and the results of their
 * test cases ({@code kind="result"}) as files of the Veridger test manifest v3, without any network call.
 *
 * <p>Registered automatically via {@code META-INF/services/org.junit.platform.launcher.TestExecutionListener} and
 * remains dormant unless at least one of {@code veridger.manifest.out} / {@code VERIDGER_MANIFEST_OUT} or
 * {@code veridger.results.out} / {@code VERIDGER_RESULTS_OUT} is configured.
 *
 * <p>When what the tests declare is wrong (no kind on a class, a number on two methods), neither file is written, and one message
 * on the standard error stream names every problem. The JUnit Platform logs an exception that a listener throws and goes on, so
 * the tests keep their results and the build does not fail by itself: the missing file does it, where the build reads it. The
 * files of an earlier run are cleared first (deleted, or emptied when they cannot be deleted), so no earlier run and no partial
 * run is left behind as the current one.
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

    /** The folder in which each JVM of a run writes the files of its own; {@link VeridgerRunParts} joins them into the outputs. */
    public static final String PROP_PARTS_DIR = "veridger.parts.dir";
    public static final String ENV_PARTS_DIR = "VERIDGER_PARTS_DIR";

    public static final String PROP_PROJECT_ROOT = "veridger.project.root";
    public static final String ENV_PROJECT_ROOT = "VERIDGER_PROJECT_ROOT";

    public static final String PROP_FRAMEWORK = "veridger.framework";
    public static final String ENV_FRAMEWORK = "VERIDGER_FRAMEWORK";

    /** The name that keeps the tests of this run apart from the other manifests of the project; else the framework. */
    public static final String PROP_SUITE = "veridger.suite";
    public static final String ENV_SUITE = "VERIDGER_SUITE";

    /** The environment of this run, when the same tests run in several ones. */
    public static final String PROP_VARIANT = "veridger.variant";
    public static final String ENV_VARIANT = "VERIDGER_VARIANT";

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

    /** The configuration of one listener session; a blank or missing value takes its default. */
    public record Config(@Nullable String manifestOut, @Nullable String resultsOut, Path projectRoot,
            String framework, String suite, @Nullable String variant, String toolName, String toolVersion,
            List<String> sourceRoots) {

        public Config(@Nullable String manifestOut, @Nullable String resultsOut, @Nullable Path projectRoot,
                @Nullable String framework, @Nullable String suite, @Nullable String variant, @Nullable String toolName,
                @Nullable String toolVersion, @Nullable List<String> sourceRoots) {
            this.manifestOut = blankToNull(manifestOut);
            this.resultsOut = blankToNull(resultsOut);
            this.projectRoot = Objects.requireNonNullElse(projectRoot, Path.of("")).toAbsolutePath().normalize();
            this.framework = Objects.requireNonNullElse(ManifestFormat.sanitizeFramework(framework), DEFAULT_FRAMEWORK);
            this.suite = Objects.requireNonNullElse(ManifestFormat.settingName(suite, "suite"), this.framework);
            this.variant = ManifestFormat.settingName(variant, "variant");
            this.toolName = Objects.requireNonNullElse(blankToNull(toolName), DEFAULT_TOOL_NAME);
            this.toolVersion = Objects.requireNonNullElse(blankToNull(toolVersion), ManifestFormat.DEFAULT_TOOL_VERSION);
            this.sourceRoots = sourceRoots == null ? List.of() : List.copyOf(sourceRoots);
        }

        /** The configuration that {@code settings} hold. */
        static Config from(Settings settings) {
            String root = setting(settings, PROP_PROJECT_ROOT, ENV_PROJECT_ROOT);
            return new Config(manifestOut(settings), resultsOut(settings),
                    root == null ? null : projectRoot(root),
                    setting(settings, PROP_FRAMEWORK, ENV_FRAMEWORK),
                    setting(settings, PROP_SUITE, ENV_SUITE),
                    setting(settings, PROP_VARIANT, ENV_VARIANT),
                    setting(settings, PROP_TOOL_NAME, ENV_TOOL_NAME),
                    setting(settings, PROP_TOOL_VERSION, ENV_TOOL_VERSION),
                    JUnitTests.parseSourceRoots(setting(settings, PROP_SOURCE_ROOTS, ENV_SOURCE_ROOTS)));
        }

        /** The file for the tests that this JVM writes, or null when none is asked for. */
        private static @Nullable String manifestOut(Settings settings) {
            return ownPart(settings, setting(settings, PROP_MANIFEST_OUT, ENV_MANIFEST_OUT), VeridgerRunParts.MANIFEST);
        }

        /** The file for the results that this JVM writes, or null when none is asked for. */
        private static @Nullable String resultsOut(Settings settings) {
            return ownPart(settings, setting(settings, PROP_RESULTS_OUT, ENV_RESULTS_OUT), VeridgerRunParts.RESULTS);
        }

        private static @Nullable String ownPart(Settings settings, @Nullable String output, String ending) {
            String parts = setting(settings, PROP_PARTS_DIR, ENV_PARTS_DIR);
            return output == null || parts == null ? output : VeridgerRunParts.ofThisJvm(parts, ending);
        }

        private static Path projectRoot(String root) {
            try {
                return SafeFileWriter.normalized(Path.of(root));
            } catch (IOException refused) {
                throw new IllegalArgumentException("the project root cannot be used: " + root, refused);
            }
        }

        private static @Nullable String setting(Settings settings, String property, String envVar) {
            return blankToNull(settings.value(property, envVar));
        }

        private static @Nullable String blankToNull(@Nullable String raw) {
            return raw == null || raw.isBlank() ? null : raw;
        }

        private String header() {
            return ManifestFormat.formatHeader(toolName, toolVersion, suite, variant);
        }
    }

    private final @Nullable Config fixedConfig;
    private final Settings settings;
    private final LongSupplier nanoClock;
    private final int maxTests;
    private final Object lock = new Object();
    private final AtomicReference<@Nullable FinishedPlan> finishedPlan;
    private final Map<String, Long> startNanosByUniqueId = new ConcurrentHashMap<>();
    /** The outcomes of the tests that have a result in the current test plan, by their unique ids. */
    private final Map<String, Outcome> outcomesInCurrentPlan = new HashMap<>();
    private RunRecorder recorder;

    /**
     * What the last finished test plan of a JVM recorded for its outputs. The next plan that writes the same outputs goes on
     * from it, whichever listener it has: a build that runs failed tests again starts a new launcher, which creates a new
     * listener. A plan takes it when it starts and leaves its own when it ends, so a launch inside a test, which starts while
     * the plan of that test runs, never adds to the records of that plan.
     */
    record FinishedPlan(@Nullable String manifestOut, @Nullable String resultsOut, RunRecorder recorder,
            @Nullable RuntimeException fatalError) {
    }

    /** The last finished plan of the listeners that the service loader creates in this JVM. */
    private static final AtomicReference<@Nullable FinishedPlan> FINISHED_PLAN_OF_JVM = new AtomicReference<>();

    /** The test plan that runs, with what its tests are read with. */
    private record ActivePlan(Config config, JUnitTests tests, TestPlan plan) {
    }

    private volatile @Nullable ActivePlan active;
    private volatile @Nullable RuntimeException fatalError;
    private @Nullable String lastManifestOut;
    private @Nullable String lastResultsOut;

    /** Default no-arg constructor for {@link java.util.ServiceLoader}: the settings are the system properties and the environment. */
    public VeridgerTestExecutionListener() {
        this(null, Settings.SYSTEM, System::nanoTime, ManifestFormat.MAX_TESTS, FINISHED_PLAN_OF_JVM);
    }

    /** Constructor with explicit configuration and deterministic clock for testing. */
    public VeridgerTestExecutionListener(Config config, LongSupplier nanoClock) {
        this(config, nanoClock, ManifestFormat.MAX_TESTS);
    }

    VeridgerTestExecutionListener(Config config, LongSupplier nanoClock, int maxTests) {
        this(config, Settings.SYSTEM, nanoClock, maxTests, new AtomicReference<>());
    }

    /** A listener that reads {@code settings} at the start of each test plan, as the default one reads the JVM. */
    VeridgerTestExecutionListener(Settings settings, LongSupplier nanoClock) {
        this(null, settings, nanoClock, ManifestFormat.MAX_TESTS, new AtomicReference<>());
    }

    private VeridgerTestExecutionListener(@Nullable Config config, Settings settings, LongSupplier nanoClock, int maxTests,
            AtomicReference<@Nullable FinishedPlan> finishedPlan) {
        if (maxTests < 1 || maxTests > ManifestFormat.MAX_TESTS) {
            throw new IllegalArgumentException("maxTests out of range: " + maxTests);
        }
        this.fixedConfig = config;
        this.settings = settings;
        this.nanoClock = nanoClock;
        this.maxTests = maxTests;
        this.recorder = new RunRecorder(maxTests);
        this.finishedPlan = finishedPlan;
    }

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        synchronized (lock) {
            Config fixed = fixedConfig;
            String manifestOut = fixed != null
                    ? fixed.manifestOut()
                    : Config.manifestOut(settings);
            String resultsOut = fixed != null
                    ? fixed.resultsOut()
                    : Config.resultsOut(settings);
            FinishedPlan previous = finishedPlan.getAndSet(null);
            active = null;
            if (manifestOut == null && resultsOut == null) {
                fatalError = null;
                lastManifestOut = null;
                lastResultsOut = null;
                return;
            }
            if (!Objects.equals(manifestOut, lastManifestOut) || !Objects.equals(resultsOut, lastResultsOut)) {
                if (previous != null && Objects.equals(manifestOut, previous.manifestOut())
                        && Objects.equals(resultsOut, previous.resultsOut())) {
                    recorder = previous.recorder();
                    fatalError = previous.fatalError();
                } else {
                    recorder = new RunRecorder(maxTests);
                    fatalError = null;
                    clearStaleOutputs(manifestOut, resultsOut);
                }
            }
            lastManifestOut = manifestOut;
            lastResultsOut = resultsOut;
            markUnfinished();
            outcomesInCurrentPlan.clear();
            startNanosByUniqueId.clear();
            try {
                Config config = fixed != null ? fixed : Config.from(settings);
                JUnitTests tests = new JUnitTests(config.projectRoot(), config.sourceRoots(), config.framework(),
                        recorder.collection());
                active = new ActivePlan(config, tests, testPlan);
                for (TestIdentifier root : testPlan.getRoots()) {
                    JUnitTests.testsBelow(testPlan, root).forEach(id -> tests.add(id, testPlan));
                }
            } catch (RuntimeException failed) {
                recordFatalLocked(failed);
                throw failed;
            }
        }
    }

    /** What a callback of the plan that runs does while it holds the lock. */
    @FunctionalInterface
    private interface Recording {
        void record(ActivePlan running);
    }

    /** Runs {@code recording} for the plan that runs; an error of it stops the recording of the whole run. */
    private void recordLocked(Recording recording) {
        synchronized (lock) {
            ActivePlan running = active;
            if (running == null || fatalError != null) {
                return;
            }
            try {
                recording.record(running);
            } catch (RuntimeException failed) {
                recordFatalLocked(failed);
                throw failed;
            }
        }
    }

    @Override
    public void dynamicTestRegistered(TestIdentifier testIdentifier) {
        if (testIdentifier.isTest()) {
            recordLocked(running -> running.tests().add(testIdentifier, running.plan()));
        }
    }

    @Override
    public void executionStarted(TestIdentifier testIdentifier) {
        if (active != null && fatalError == null && testIdentifier.isTest()) {
            startNanosByUniqueId.put(testIdentifier.getUniqueId(), nanoClock.getAsLong());
        }
    }

    @Override
    public void executionSkipped(TestIdentifier testIdentifier, String reason) {
        recordLocked(running -> recordSkip(running, testIdentifier, reason));
    }

    /** Records a skip for every test at and below {@code skipped} that has no result of its own in this plan. */
    private void recordSkip(ActivePlan running, TestIdentifier skipped, @Nullable String reason) {
        for (TestIdentifier id : JUnitTests.testsBelow(running.plan(), skipped)) {
            TestEntry test = running.tests().add(id, running.plan());
            if (outcomesInCurrentPlan.putIfAbsent(id.getUniqueId(), Outcome.SKIP) == null) {
                recorder.addAttempt(test, id, running.plan(), Outcome.SKIP, null, reason);
            }
        }
    }

    @Override
    public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
        Long durationMs = elapsedMillis(testIdentifier);
        Throwable thrown = testExecutionResult.getThrowable().orElse(null);
        recordLocked(running -> {
            if (testIdentifier.isTest()) {
                TestEntry test = running.tests().add(testIdentifier, running.plan());
                Outcome outcome = outcomeOf(testExecutionResult.getStatus(), thrown);
                outcomesInCurrentPlan.put(testIdentifier.getUniqueId(), outcome);
                recorder.addAttempt(test, testIdentifier, running.plan(), outcome, durationMs, messageOf(thrown));
                return;
            }
            switch (testExecutionResult.getStatus()) {
                case SUCCESSFUL -> recorder.addSuccessAround(testIdentifier, passedIn(running, testIdentifier));
                case ABORTED -> recordSkip(running, testIdentifier, messageOf(thrown));
                case FAILED -> recorder.addFailureAround(testIdentifier, testsOf(running, testIdentifier), messageOf(thrown));
            }
        });
    }

    /** The names of the tests that a container holds, and of the test that the container is an invocation of. */
    private static Set<String> testsOf(ActivePlan running, TestIdentifier container) {
        Set<String> names = new LinkedHashSet<>();
        for (TestIdentifier id : JUnitTests.testsBelow(running.plan(), container)) {
            names.add(running.tests().add(id, running.plan()).name());
        }
        if (JUnitTests.belongsToMethod(container, running.plan())) {
            names.add(running.tests().add(container, running.plan()).name());
        }
        return names;
    }

    /** The names of the tests that ran in the container in this plan and passed: a run of them passed, and none failed. */
    private Set<String> passedIn(ActivePlan running, TestIdentifier container) {
        // the outcome of a run is the one of its last try
        Map<String, Outcome> outcomeOfRun = new HashMap<>();
        Map<String, String> testOfRun = new HashMap<>();
        for (TestIdentifier id : JUnitTests.testsBelow(running.plan(), container)) {
            Outcome outcome = outcomesInCurrentPlan.get(id.getUniqueId());
            if (outcome != null) {
                String run = JUnitTests.runOf(id, running.plan());
                outcomeOfRun.put(run, outcome);
                testOfRun.put(run, running.tests().add(id, running.plan()).name());
            }
        }
        Set<String> passed = new HashSet<>();
        Set<String> failed = new HashSet<>();
        outcomeOfRun.forEach((run, outcome) -> {
            if (outcome == Outcome.PASS) {
                passed.add(testOfRun.get(run));
            } else if (outcome.isFailure()) {
                failed.add(testOfRun.get(run));
            }
        });
        passed.removeAll(failed);
        return passed;
    }

    private @Nullable Long elapsedMillis(TestIdentifier testIdentifier) {
        Long startedAt = startNanosByUniqueId.remove(testIdentifier.getUniqueId());
        return startedAt == null ? null : Math.max(0L, (nanoClock.getAsLong() - startedAt) / 1_000_000L);
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        synchronized (lock) {
            ActivePlan finished = active;
            if (finished == null && fatalError == null) {
                return;
            }
            active = null;
            outcomesInCurrentPlan.clear();
            startNanosByUniqueId.clear();
            finishedPlan.set(new FinishedPlan(lastManifestOut, lastResultsOut, recorder, fatalError));
            RuntimeException recordedFatal = fatalError;
            if (recordedFatal != null || finished == null) {
                clearOutputsOnFatal(Objects.requireNonNull(recordedFatal));
                System.err.println("[veridger-junit5-adapter] FATAL: " + recordedFatal.getMessage()
                        + " (NDJSON outputs were cleared to prevent stale or partial results)");
                throw recordedFatal;
            }
            write(finished.config());
        }
    }

    /**
     * Writes the files that are set, both or neither. The problems of what the tests declare are told every time a plan ends: a
     * plan that runs failed tests again does not make them right.
     */
    private void write(Config config) {
        String manifestOut = config.manifestOut();
        String resultsOut = config.resultsOut();
        try {
            recorder.collection().requireNoProblems(manifestOut != null);
            if (manifestOut != null) {
                SafeFileWriter.writeLinesAtomically(manifestOut, ManifestFormat.file(config.header(), recorder.testLines()));
            }
            if (resultsOut != null) {
                SafeFileWriter.writeLinesAtomically(resultsOut, ManifestFormat.file(config.header(), recorder.resultLines()));
                String notice = recorder.unnumberedNotice();
                if (notice != null) {
                    System.err.println("[veridger-junit5-adapter] WARN: " + notice);
                }
            }
            String mark = unfinishedMark();
            if (mark != null) {
                SafeFileWriter.clearStaleOutput(mark);
            }
        } catch (IllegalStateException refused) {
            clearOutputsOnFatal(refused);
            System.err.println("[veridger-junit5-adapter] FATAL: " + refused.getMessage());
            throw refused;
        } catch (IOException failed) {
            UncheckedIOException unwritten = new UncheckedIOException("failed to write Veridger NDJSON output", failed);
            clearOutputsOnFatal(unwritten);
            System.err.println("[veridger-junit5-adapter] FATAL: failed to write NDJSON output: " + failed.getMessage());
            throw unwritten;
        }
    }

    /** The mark that this JVM has not written its parts yet; null when the run has no parts folder. */
    private @Nullable String unfinishedMark() {
        String parts = fixedConfig != null ? null : Config.setting(settings, PROP_PARTS_DIR, ENV_PARTS_DIR);
        return parts == null ? null : VeridgerRunParts.ofThisJvm(parts, VeridgerRunParts.UNFINISHED);
    }

    private void markUnfinished() {
        String mark = unfinishedMark();
        if (mark == null) {
            return;
        }
        try {
            SafeFileWriter.writeLinesAtomically(mark, List.of());
        } catch (IOException failed) {
            throw new UncheckedIOException("failed to write to the folder of the parts", failed);
        }
    }

    private void recordFatalLocked(RuntimeException err) {
        fatalError = err;
        recorder = new RunRecorder(maxTests);
        active = null;
        clearOutputsOnFatal(err);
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

    /** Clears the outputs after an error; an output that cannot be cleared is attached to {@code fatal}. */
    private void clearOutputsOnFatal(RuntimeException fatal) {
        for (String path : new @Nullable String[] { lastManifestOut, lastResultsOut }) {
            try {
                SafeFileWriter.clearStaleOutput(path);
            } catch (IOException cleanupFailed) {
                fatal.addSuppressed(cleanupFailed);
                System.err.println("[veridger-junit5-adapter] FATAL: failed to clear output " + path + ": "
                        + cleanupFailed.getMessage());
            }
        }
    }

    private static Outcome outcomeOf(TestExecutionResult.Status status, @Nullable Throwable thrown) {
        return switch (status) {
            case SUCCESSFUL -> Outcome.PASS;
            case ABORTED -> Outcome.SKIP;
            case FAILED -> thrown == null || thrown instanceof AssertionError ? Outcome.FAIL : Outcome.ERROR;
        };
    }

    /** The message of an exception, or its name when it has none that says anything; null without an exception. */
    private static @Nullable String messageOf(@Nullable Throwable throwable) {
        if (throwable == null) {
            return null;
        }
        return Objects.requireNonNullElse(ManifestFormat.sanitizeMessage(throwable.getMessage()),
                throwable.getClass().getSimpleName());
    }
}
