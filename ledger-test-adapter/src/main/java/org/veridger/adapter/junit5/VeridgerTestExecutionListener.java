// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.platform.engine.ConfigurationParameters;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.veridger.adapter.junit5.ClassTemplateTests.TemplateTest;
import org.veridger.adapter.junit5.RunResult.Outcome;

/**
 * JUnit Platform {@link TestExecutionListener} that writes the tests of a run ({@code kind="test"}) and the results of their
 * test cases ({@code kind="result"}) as files of the Veridger test manifest v3, without any network call.
 *
 * <p>Registered automatically via {@code META-INF/services/org.junit.platform.launcher.TestExecutionListener} and
 * remains dormant unless at least one of {@code veridger.manifest.out} / {@code VERIDGER_MANIFEST_OUT} or
 * {@code veridger.results.out} / {@code VERIDGER_RESULTS_OUT} is configured. A setting is a configuration parameter of the launch,
 * which JUnit also takes from the system properties, else the environment variable.
 *
 * <p>When what the tests declare is wrong (no kind on a class, a number on two methods), neither file is written, and one message
 * on the standard error stream names every problem. The JUnit Platform logs an exception that a listener throws and goes on, so
 * the tests keep their results and the build does not fail by itself: the missing file does it, where the build reads it. The
 * files of an earlier run are cleared first (deleted, or emptied when they cannot be deleted), so no earlier run and no partial
 * run is left behind as the current one.
 *
 * <p>A dry run of the JUnit Platform ({@code junit.platform.execution.dryRun.enabled}) runs no test: the manifest is written
 * as the discovery writes it, and no result.
 *
 * <p>Thread-safe under JUnit 5 parallel execution and accumulates attempts across multiple {@link TestPlan} cycles
 * within the same JVM (for example Surefire {@code rerunFailingTestsCount}), also when each cycle has a launcher, and so a
 * listener, of its own.
 */
public final class VeridgerTestExecutionListener implements TestExecutionListener {

    private static final System.Logger LOG = System.getLogger(VeridgerTestExecutionListener.class.getName());

    public static final String PROP_MANIFEST_OUT = "veridger.manifest.out";
    public static final String ENV_MANIFEST_OUT = "VERIDGER_MANIFEST_OUT";

    public static final String PROP_RESULTS_OUT = "veridger.results.out";
    public static final String ENV_RESULTS_OUT = "VERIDGER_RESULTS_OUT";

    /** The folder in which each JVM of a run writes the files of its own; {@link VeridgerRunParts} joins them into the outputs. */
    public static final String PROP_PARTS_DIR = "veridger.parts.dir";
    public static final String ENV_PARTS_DIR = "VERIDGER_PARTS_DIR";

    /** The name of the build that runs the tests, which stands before the names of the files in the parts folder. */
    public static final String PROP_RUN_ID = "veridger.run.id";

    /** The parameter of the JUnit Platform that runs no test. */
    private static final String PROP_DRY_RUN = "junit.platform.execution.dryRun.enabled";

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

    /**
     * What the files of one test plan say besides its tests; a blank or missing setting takes its default.
     *
     * @param suite   the framework when none is set
     * @param variant null when none is set
     */
    record Config(Path projectRoot, String framework, String suite, @Nullable String variant, String toolName, String toolVersion,
            List<String> sourceRoots) {

        /** The configuration that the parameters of a test plan and the environment hold. */
        static Config from(ConfigurationParameters settings) {
            String framework = Objects.requireNonNullElse(
                    ManifestFormat.sanitizeFramework(setting(settings, PROP_FRAMEWORK, ENV_FRAMEWORK)), DEFAULT_FRAMEWORK);
            return new Config(
                    projectRoot(Objects.requireNonNullElse(setting(settings, PROP_PROJECT_ROOT, ENV_PROJECT_ROOT), "")),
                    framework,
                    Objects.requireNonNullElse(
                            ManifestFormat.settingName(setting(settings, PROP_SUITE, ENV_SUITE), "suite"), framework),
                    ManifestFormat.settingName(setting(settings, PROP_VARIANT, ENV_VARIANT), "variant"),
                    Objects.requireNonNullElse(setting(settings, PROP_TOOL_NAME, ENV_TOOL_NAME), DEFAULT_TOOL_NAME),
                    Objects.requireNonNullElse(setting(settings, PROP_TOOL_VERSION, ENV_TOOL_VERSION),
                            ManifestFormat.DEFAULT_TOOL_VERSION),
                    JUnitTests.parseSourceRoots(setting(settings, PROP_SOURCE_ROOTS, ENV_SOURCE_ROOTS)));
        }

        private static Path projectRoot(String root) {
            try {
                return SafeFileWriter.normalized(Path.of(root));
            } catch (IOException refused) {
                throw new IllegalArgumentException("the project root cannot be used: " + root, refused);
            }
        }

        /**
         * The value that the launch, a system property of the JVM or {@code junit-platform.properties} gives to {@code property},
         * in the order in which JUnit looks for it; without one the value of the environment variable, or null.
         */
        private static @Nullable String setting(ConfigurationParameters settings, String property, String environmentVariable) {
            return settings.get(property).filter(value -> !value.isBlank()).or(() ->
                    Optional.ofNullable(System.getenv(environmentVariable)).filter(value -> !value.isBlank())).orElse(null);
        }

        private String header() {
            return ManifestFormat.formatHeader(toolName, toolVersion, suite, variant);
        }
    }

    /**
     * The files that this JVM writes for a test plan, each null when it is not asked for.
     *
     * @param mark the mark that this JVM has not written its parts yet; null when the run has no parts folder
     */
    private record Outputs(@Nullable String manifest, @Nullable String results, @Nullable String mark) {

        private static final Outputs NONE = new Outputs(null, null, null);

        static Outputs from(ConfigurationParameters settings) {
            String manifest = Config.setting(settings, PROP_MANIFEST_OUT, ENV_MANIFEST_OUT);
            String results = Config.setting(settings, PROP_RESULTS_OUT, ENV_RESULTS_OUT);
            String parts = Config.setting(settings, PROP_PARTS_DIR, ENV_PARTS_DIR);
            if (manifest == null && results == null) {
                return NONE;
            }
            if (parts == null) {
                return new Outputs(manifest, results, null);
            }
            String run = settings.get(PROP_RUN_ID).filter(value -> !value.isBlank()).orElse(null);
            return new Outputs(manifest == null ? null : VeridgerRunParts.ofThisJvm(parts, run, VeridgerRunParts.MANIFEST),
                    results == null ? null : VeridgerRunParts.ofThisJvm(parts, run, VeridgerRunParts.RESULTS),
                    VeridgerRunParts.ofThisJvm(parts, run, VeridgerRunParts.UNFINISHED));
        }
    }

    private final Object lock = new Object();
    private final Map<String, Long> startNanosByUniqueId = new ConcurrentHashMap<>();
    /** The outcomes of the tests that have a result in the current test plan, by their unique ids, in the order they finished. */
    private final LinkedHashMap<String, Outcome> outcomesInCurrentPlan = new LinkedHashMap<>();
    private RunRecorder recorder = new RunRecorder();
    private Outputs outputs = Outputs.NONE;
    /** The outputs of the plan that runs, held against other runs; null between plans. */
    private @Nullable OutputLocks held;

    /**
     * What a finished test plan recorded for its outputs. The next plan of the same thread goes on from it when it writes the same
     * outputs, whichever listener it has: a build that runs failed tests again starts a new launcher, which creates a new
     * listener. A plan takes it when it starts and leaves its own when it ends, so a launch inside a test, which starts while
     * the plan of that test runs, never adds to the records of that plan.
     */
    private record FinishedPlan(Outputs outputs, RunRecorder recorder, @Nullable RuntimeException fatalError) {
    }

    /**
     * The last finished plan of each thread that launches tests; a build that runs failed tests again does so from the same thread.
     * One plan is kept, and only as long as its thread, for a JVM may run any number of them.
     */
    private static final Map<Thread, FinishedPlan> FINISHED_PLANS = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * The test plan that runs, with what its tests are read with.
     *
     * @param inTemplates the tests of its class templates, which come into the plan with their invocations only
     * @param dryRun      whether no test runs: then only the tests that the plan has at its start count
     */
    private record ActivePlan(Config config, JUnitTests tests, TestPlan plan, List<TemplateTest> inTemplates, boolean dryRun) {
    }

    private volatile @Nullable ActivePlan active;
    private volatile @Nullable RuntimeException fatalError;

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        synchronized (lock) {
            active = null;
            fatalError = null;
            ConfigurationParameters settings = testPlan.getConfigurationParameters();
            outputs = Outputs.from(settings);
            release();
            if (Objects.equals(outputs, Outputs.NONE)) {
                return;
            }
            hold();
            FinishedPlan previous = FINISHED_PLANS.remove(Thread.currentThread());
            if (previous == null || !Objects.equals(previous.outputs(), outputs)) {
                recorder = new RunRecorder();
                clearStaleOutputs(outputs);
            } else {
                recorder = previous.recorder();
                fatalError = previous.fatalError();
            }
            markUnfinished(outputs);
            outcomesInCurrentPlan.clear();
            startNanosByUniqueId.clear();
            try {
                Config config = Config.from(settings);
                JUnitTests tests = new JUnitTests(config.projectRoot(), config.sourceRoots(), config.framework(),
                        recorder.collection());
                boolean dryRun = settings.getBoolean(PROP_DRY_RUN).orElse(false);
                active = new ActivePlan(config, tests, testPlan, tests.addAll(testPlan), dryRun);
                if (dryRun && outputs.results() != null) {
                    LOG.log(System.Logger.Level.INFO, "no results are written, because this is a dry run: no test runs");
                }
            } catch (RuntimeException failed) {
                recordFatalLocked(failed);
                throw failed;
            }
        }
    }

    /**
     * Holds the outputs before anything of them is cleared. The files of a parts folder need no hold, for each JVM writes files
     * of its own name; {@link VeridgerRunParts} holds what it joins them into. A plan whose outputs another run holds records
     * nothing and leaves them as they are.
     */
    private void hold() {
        if (outputs.mark() != null) {
            return;
        }
        try {
            held = OutputLocks.hold(outputs.manifest(), outputs.results());
        } catch (IOException inUse) {
            outputs = Outputs.NONE;
            LOG.log(System.Logger.Level.ERROR, inUse.getMessage());
            throw new UncheckedIOException(inUse.getMessage(), inUse);
        }
    }

    private void release() {
        if (held != null) {
            held.close();
            held = null;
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
            if (running == null || fatalError != null || running.dryRun()) {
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
            startNanosByUniqueId.put(testIdentifier.getUniqueId(), System.nanoTime());
        }
    }

    @Override
    public void executionSkipped(TestIdentifier testIdentifier, String reason) {
        recordLocked(running -> recordSkip(running, testIdentifier, reason));
    }

    /** Records a skip for every test at and below {@code skipped} that has no result of its own in this plan. */
    private void recordSkip(ActivePlan running, TestIdentifier skipped, @Nullable String reason) {
        Set<String> planned = testsOf(running, skipped);
        Set<String> withoutARun = templateTestsOf(running, skipped);
        withoutARun.removeAll(planned);
        recorder.addSkipAround(skipped, withoutARun, reason);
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
                outcomesInCurrentPlan.putLast(testIdentifier.getUniqueId(), outcome);
                recorder.addAttempt(test, testIdentifier, running.plan(), outcome, durationMs, messageOf(thrown));
                return;
            }
            switch (testExecutionResult.getStatus()) {
                case SUCCESSFUL -> recorder.addSuccessAround(testIdentifier,
                        () -> passedIn(running, testIdentifier));
                case ABORTED -> recordSkip(running, testIdentifier, messageOf(thrown));
                case FAILED -> recorder.addFailureAround(testIdentifier, allTestsOf(running, testIdentifier),
                        messageOf(thrown));
            }
        });
    }

    /** The names of the tests that a container holds, also of those whose runs never came into the plan. */
    private static Set<String> allTestsOf(ActivePlan running, TestIdentifier container) {
        Set<String> names = testsOf(running, container);
        names.addAll(templateTestsOf(running, container));
        return names;
    }

    /** The names of the tests of class templates at and below a container. */
    private static Set<String> templateTestsOf(ActivePlan running, TestIdentifier container) {
        return running.inTemplates().stream().filter(test -> test.isIn(container)).map(test -> running.tests().add(test).name())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** The names of the tests of the plan that a container holds, and of the test that the container is an invocation of. */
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
        // the outcome of a run is the one of the try that finished last, as for the result of the test itself
        Map<String, TestIdentifier> below = JUnitTests.testsBelow(running.plan(), container).stream()
                .collect(Collectors.toMap(TestIdentifier::getUniqueId, Function.identity()));
        Map<String, Outcome> outcomeOfRun = new HashMap<>();
        Map<String, String> testOfRun = new HashMap<>();
        outcomesInCurrentPlan.forEach((uniqueId, outcome) -> {
            TestIdentifier id = below.get(uniqueId);
            if (id != null) {
                String run = JUnitTests.runOf(id, running.plan());
                outcomeOfRun.put(run, outcome);
                testOfRun.put(run, running.tests().add(id, running.plan()).name());
            }
        });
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
        return startedAt == null ? null : Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);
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
            FINISHED_PLANS.put(Thread.currentThread(), new FinishedPlan(outputs, recorder, fatalError));
            RuntimeException recordedFatal = fatalError;
            try {
                if (recordedFatal != null || finished == null) {
                    clearOutputsOnFatal(Objects.requireNonNull(recordedFatal));
                    LOG.log(System.Logger.Level.ERROR, recordedFatal.getMessage()
                            + " (NDJSON outputs were cleared to prevent stale or partial results)");
                    throw recordedFatal;
                }
                write(finished.config(), finished.dryRun());
            } finally {
                release();
            }
        }
    }

    /**
     * Writes the files that are set, both or neither. The problems of what the tests declare are told every time a plan ends: a
     * plan that runs failed tests again does not make them right.
     */
    private void write(Config config, boolean dryRun) {
        String manifestOut = outputs.manifest();
        // a dry run has no result; the file of an earlier run was cleared when the plan started
        String resultsOut = dryRun ? null : outputs.results();
        try {
            recorder.collection().requireNoProblems(manifestOut != null);
            if (manifestOut != null) {
                SafeFileWriter.writeLinesAtomically(manifestOut, ManifestFormat.file(config.header(), recorder.testLines()));
            }
            if (resultsOut != null) {
                SafeFileWriter.writeLinesAtomically(resultsOut,
                        ManifestFormat.file(config.header(), recorder.resultLines(outputs.mark() != null)));
                String notice = recorder.unnumberedNotice();
                if (notice != null) {
                    LOG.log(System.Logger.Level.WARNING, notice);
                }
            }
            SafeFileWriter.clearStaleOutput(outputs.mark());
        } catch (IllegalStateException refused) {
            clearOutputsOnFatal(refused);
            LOG.log(System.Logger.Level.ERROR, refused.getMessage());
            throw refused;
        } catch (IOException failed) {
            UncheckedIOException unwritten = new UncheckedIOException("failed to write Veridger NDJSON output", failed);
            clearOutputsOnFatal(unwritten);
            LOG.log(System.Logger.Level.ERROR, "failed to write NDJSON output: " + failed.getMessage());
            throw unwritten;
        }
    }

    private static void markUnfinished(Outputs outputs) {
        String mark = outputs.mark();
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
        recorder = new RunRecorder();
        active = null;
        clearOutputsOnFatal(err);
        LOG.log(System.Logger.Level.ERROR, err.getMessage());
    }

    /**
     * Clears the outputs of an earlier run before a test plan writes new ones. An output that cannot be cleared is
     * reported and left to the plan: its write replaces the file, and a plan that fails clears it again.
     */
    private static void clearStaleOutputs(Outputs outputs) {
        for (String path : new @Nullable String[] { outputs.manifest(), outputs.results() }) {
            try {
                SafeFileWriter.clearStaleOutput(path);
            } catch (IOException cleanupFailed) {
                LOG.log(System.Logger.Level.WARNING, "failed to clear stale output "
                        + path + ": " + cleanupFailed.getMessage());
            }
        }
    }

    /** Clears the outputs after an error; an output that cannot be cleared is attached to {@code fatal}. */
    private void clearOutputsOnFatal(RuntimeException fatal) {
        for (String path : new @Nullable String[] { outputs.manifest(), outputs.results() }) {
            try {
                SafeFileWriter.clearStaleOutput(path);
            } catch (IOException cleanupFailed) {
                fatal.addSuppressed(cleanupFailed);
                LOG.log(System.Logger.Level.ERROR, "failed to clear output " + path + ": "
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
