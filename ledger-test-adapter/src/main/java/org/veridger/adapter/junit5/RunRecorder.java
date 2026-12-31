// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.veridger.adapter.junit5.RunResult.Outcome;

/**
 * The tests and the results of the test plans that write one pair of files. A later plan of the same JVM goes on from it, so
 * that a test that is run again is a retry of the same run. It is not safe for several threads: the listener locks around it.
 */
final class RunRecorder {

    private static final System.Logger LOG = System.getLogger(RunRecorder.class.getName());

    /** The part of a test that a failure around it makes: a set-up or a tear-down of the class, or a source of values. */
    static final String OUTSIDE_PART = "(outside the test)";

    @Getter(AccessLevel.PACKAGE)
    private final TestCollection collection = new TestCollection();
    /** The runs of each test, by what tells the runs apart. */
    private final Map<String, Map<String, Run>> runsOfTest = new LinkedHashMap<>();
    /** The tests that the failure of a container reached, by the unique id of the container, over all plans. */
    private final Map<String, Set<String>> failedContainers = new HashMap<>();

    /** One run of a test with its retries. */
    private record Run(String part, AttemptFold attempts) {
    }

    /** Records one try of the test {@code test}, which {@code identifier} is a run of. */
    void addAttempt(TestEntry test, TestIdentifier identifier, TestPlan plan, Outcome outcome, @Nullable Long durationMs,
            @Nullable String message) {
        run(test.name(), JUnitTests.runOf(identifier, plan), JUnitTests.partOf(identifier, plan))
                .addAttempt(outcome, durationMs, message);
    }

    /** Records that none of these tests ran, because {@code container} was skipped before their runs were known. */
    void addSkipAround(TestIdentifier container, Set<String> tests, @Nullable String message) {
        tests.forEach(name -> run(name, outside(container), OUTSIDE_PART).addAttempt(Outcome.SKIP, null, message));
    }

    /**
     * Records the failure of {@code container} for the tests that it holds, also for one that never ran, so that none of them
     * looks passed. A test that the source switches off did not need the container.
     */
    void addFailureAround(TestIdentifier container, Set<String> tests, @Nullable String message) {
        boolean numbered = false;
        Set<String> reached = new HashSet<>();
        for (String name : tests) {
            TestEntry test = collection.find(name);
            if (test != null && !test.disabled()) {
                run(name, outside(container), OUTSIDE_PART).addOutcome(Outcome.ERROR, message);
                reached.add(name);
                numbered |= !test.caseIds().isEmpty();
            }
        }
        failedContainers.computeIfAbsent(container.getUniqueId(), _ -> new HashSet<>()).addAll(reached);
        if (!numbered) {
            LOG.log(System.Logger.Level.WARNING, "a failure outside the tests reaches no test with a number, so no "
                    + "result holds it: " + container.getDisplayName() + (message == null ? "" : ": " + message));
        }
    }

    /**
     * A container that failed in an earlier plan and succeeds now passed on a retry, but only for the tests in {@code passed},
     * which ran in it and passed: the others keep the failure, for nothing shows that they hold. The tests that passed are
     * only asked for when the container failed before, as finding them takes all the outcomes of the plan.
     */
    void addSuccessAround(TestIdentifier container, Supplier<Set<String>> passed) {
        Set<String> failed = failedContainers.get(container.getUniqueId());
        if (failed == null) {
            return;
        }
        for (String name : passed.get()) {
            if (failed.remove(name)) {
                run(name, outside(container), OUTSIDE_PART).addOutcome(Outcome.PASS, null);
            }
        }
    }

    /** What tells the run around the tests of a container from the runs of the tests. */
    private static String outside(TestIdentifier container) {
        return "outside:" + container.getUniqueId();
    }

    private AttemptFold run(String test, String run, String part) {
        return runsOfTest.computeIfAbsent(test, _ -> new LinkedHashMap<>()).computeIfAbsent(run,
                _ -> new Run(ManifestFormat.displayName(part), new AttemptFold())).attempts();
    }

    /** The lines of the tests, in the order they came first. */
    List<String> testLines() {
        return collection.tests().stream().map(ManifestFormat::formatTest).toList();
    }

    /**
     * One line for each test case that has a result, in the order of the tests. A test that the source switches off has none:
     * the manifest says so, and the server takes no result for it.
     *
     * @param oneJvmOfSeveral whether the lines are joined with those of other JVMs of the same run
     */
    List<String> resultLines(boolean oneJvmOfSeveral) {
        List<String> lines = new ArrayList<>();
        for (TestEntry test : collection.tests()) {
            Map<String, Run> runs = runsOfTest.get(test.name());
            if (runs != null && !test.disabled()) {
                CaseResult result = CaseResult.ofRuns(runs.values().stream()
                        .map(run -> new CaseResult.Part(null, run.part(), run.attempts().result())).toList());
                test.caseIds().forEach(caseId -> lines.add(oneJvmOfSeveral ? ManifestFormat.formatResultOfOneJvm(caseId, result)
                        : ManifestFormat.formatResult(caseId, result, null)));
            }
        }
        return lines;
    }

    /** What a person is told about the tests that have no result because they have no number; null when there is none. */
    @Nullable String unnumberedNotice() {
        List<TestEntry> tests = collection.tests();
        long unnumbered = tests.stream().filter(test -> test.caseIds().isEmpty()).count();
        return unnumbered == 0 ? null
                : unnumbered + " of " + tests.size() + " tests have no test case number, so no result is recorded for them";
    }
}
