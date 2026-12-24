// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.tests.ingest.JUnitXmlReader.XmlCase;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;

/**
 * Folds the tests of one or more JUnit XML files into one result for each case number they carry. A name that one file lists more
 * than once is a retry that the tool writes as another {@code testcase}: the last attempt counts, as in the
 * files of the adapters. A pass after a failure is flaky, and a failure that no later pass follows makes the worst attempt count. The same name in another file is another run of the same part, so
 * the worse outcome stays: a pass there hides no failure here. Tests of different names with one number are the parts of its case.
 */
public final class XmlCaseMerger {

    /** The tests by name, in the order they came first. */
    private final Map<String, Test> tests = new LinkedHashMap<>();
    private final Set<String> numbers = new HashSet<>();
    private int file;

    /** Tells that the tests added from now on come from another file. */
    public void startFile() {
        file++;
    }

    /** Adds one test; refuses the {@link IngestLimits#MAX_CASES}+1-th name and the same count of case numbers. */
    public void add(XmlCase found) {
        Test test = tests.get(found.name());
        if (test == null) {
            if (tests.size() >= IngestLimits.MAX_CASES) {
                throw new IngestFormatException(IngestProblem.TOO_MANY_CASES, found.line());
            }
            test = new Test(found.line());
            tests.put(found.name(), test);
        }
        test.add(file, found);
        numbers.addAll(found.caseIds());
        if (numbers.size() > IngestLimits.MAX_CASES) {
            throw new IngestFormatException(IngestProblem.TOO_MANY_CASES, found.line());
        }
    }

    /** How many case numbers have a result. */
    public int size() {
        return numbers.size();
    }

    /** How many tests there are, told apart by their names. */
    public int tests() {
        return tests.size();
    }

    /** How many of the tests carry no case number, so that no result is recorded for them. */
    public int unnumbered() {
        return (int) tests.values().stream().filter(test -> test.caseIds.isEmpty()).count();
    }

    /** One result for each case number, in the order the numbers came first. */
    public List<ResultLine> results() {
        Map<String, Map<String, Test>> byCase = new LinkedHashMap<>();
        tests.forEach((name, test) -> test.caseIds.forEach(
                caseId -> byCase.computeIfAbsent(caseId, _ -> new LinkedHashMap<>()).put(name, test)));
        List<ResultLine> out = new ArrayList<>(byCase.size());
        byCase.forEach((caseId, parts) -> {
            boolean several = parts.size() > 1;
            TestCaseResult result = parts.entrySet().stream().map(e -> e.getValue().result(several ? e.getKey() : null))
                    .reduce(TestCaseResult::mergedWith).orElseThrow();
            out.add(new ResultLine(caseId, result, parts.values().iterator().next().line));
        });
        return out;
    }

    /** One test, told by its name, with its runs in the files that hold it. */
    @RequiredArgsConstructor
    private static final class Test {

        private final long line;
        private final Set<String> caseIds = new LinkedHashSet<>();
        private final Map<Integer, Run> runs = new LinkedHashMap<>();

        void add(int file, XmlCase found) {
            caseIds.addAll(found.caseIds());
            runs.computeIfAbsent(file, _ -> new Run()).add(found);
        }

        /** The result of the runs as the one part {@code part}. */
        TestCaseResult result(@Nullable String part) {
            return runs.values().stream().map(run -> run.result(part)).reduce(TestCaseResult::mergedWith).orElseThrow();
        }
    }

    /** The attempts of one test in one file. */
    private static final class Run {

        private int attempts;
        private boolean passed;
        private boolean lastPassed;
        private boolean failed;
        private @Nullable TestOutcome worst;
        private @Nullable String worstMessage;
        private @Nullable String failMessage;
        private @Nullable Long durationMs;

        void add(XmlCase found) {
            attempts = Math.min(TestCaseResult.MAX_ATTEMPTS, attempts + 1 + found.failedAttempts());
            TestOutcome outcome = found.outcome();
            lastPassed = outcome == TestOutcome.PASS;
            if (found.failedAttempts() > 0 || outcome == TestOutcome.FAIL || outcome == TestOutcome.ERROR) {
                failed = true;
                failMessage = failMessage == null ? found.message() : failMessage;
            }
            if (lastPassed) {
                passed = true;
            } else if (worst == null || JUnitXmlReader.rank(outcome) > JUnitXmlReader.rank(worst)) {
                worst = outcome;
                worstMessage = found.message();
            }
            Long took = found.durationMs();
            if (took != null) {
                long before = durationMs == null ? 0 : durationMs;
                durationMs = took > Long.MAX_VALUE - before ? Long.MAX_VALUE : before + took;
            }
        }

        TestCaseResult result(@Nullable String part) {
            boolean pass = lastPassed || (passed && !failed);
            TestOutcome outcome = pass ? TestOutcome.PASS : Objects.requireNonNull(worst);
            boolean flaky = pass && failed;
            String message = pass ? (flaky ? failMessage : null) : worstMessage;
            return new TestCaseResult(outcome, flaky, flaky ? Math.max(2, attempts) : attempts, durationMs, message, 1,
                    List.of(new TestResultPart(null, part, outcome, flaky, durationMs,
                            ResultMessage.of(message, ResultMessage.MAX_PART_CHARS))));
        }
    }
}
