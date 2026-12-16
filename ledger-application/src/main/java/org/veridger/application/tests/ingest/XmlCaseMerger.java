// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.veridger.application.tests.ingest.JUnitXmlReader.XmlCase;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.TestCaseText;

/**
 * Folds the cases of one or more JUnit XML files into one result per key. A key that a file lists more than once (a retry
 * that the tool writes as another {@code testcase}, or the same test in two files) is one case: it passed when any attempt
 * passed, and then counts as passed on a retry when an attempt failed; otherwise its outcome is the worst one (ERROR, then FAIL,
 * then SKIP). The attempts add up, at most 100.
 */
public final class XmlCaseMerger {

    private static final int MAX_ATTEMPTS = 100;

    private final Map<String, Folded> byKey = new LinkedHashMap<>();

    /** Adds one case; refuses the {@link IngestLimits#MAX_CASES}+1-th key. */
    public void add(XmlCase found) {
        Folded folded = byKey.get(found.key().value());
        if (folded == null) {
            if (byKey.size() >= IngestLimits.MAX_CASES) {
                throw new IngestFormatException(IngestProblem.TOO_MANY_CASES, found.line());
            }
            folded = new Folded(found);
            byKey.put(found.key().value(), folded);
        }
        folded.add(found);
    }

    /** How many keys there are. */
    public int size() {
        return byKey.size();
    }

    /** One result for each key, in the order the keys came first. */
    public List<ResultLine> results() {
        List<ResultLine> out = new ArrayList<>(byKey.size());
        for (Folded folded : byKey.values()) {
            out.add(folded.result());
        }
        return out;
    }

    /** One case of a v2 manifest for each key, in the order the keys came first; {@code framework} may be null. */
    public List<CaseLine> cases(String framework) {
        return cases(framework, "UNIT");
    }

    /** One case of a v2 manifest for each key with explicit {@code defaultKind}. */
    public List<CaseLine> cases(String framework, String defaultKind) {
        String kind = TestCaseText.requiredKindCode(defaultKind, "kind");
        List<CaseLine> out = new ArrayList<>(byKey.size());
        for (Folded folded : byKey.values()) {
            XmlCase first = folded.first;
            String rawLabel = first.name() != null && !first.name().isBlank() ? first.name() : first.key().value();
            String purpose = TestCaseText.clipPurpose(rawLabel);
            if (purpose.isEmpty()) {
                purpose = TestCaseText.clipPurpose(first.key().value());
            }
            if (purpose.isEmpty()) {
                purpose = first.key().value();
            }
            String title = TestCaseText.clipTitle(purpose);
            if (title.isEmpty()) {
                title = TestCaseText.clipTitle(first.key().value());
            }
            out.add(new CaseLine(kind, first.key(), title, purpose, null, null, null, null, framework, first.file(),
                    List.of(), false, first.line()));
        }
        return out;
    }

    private static final class Folded {

        private final XmlCase first;
        private int attempts;
        private boolean passed;
        private boolean failed;
        private TestOutcome worst;
        private String worstMessage;
        private String failMessage;
        private Long durationMs;

        Folded(XmlCase first) {
            this.first = first;
        }

        void add(XmlCase found) {
            attempts += 1 + found.failedAttempts();
            if (found.failedAttempts() > 0) {
                failed = true;
                failMessage = failMessage == null ? found.message() : failMessage;
            }
            TestOutcome outcome = found.outcome();
            if (outcome == TestOutcome.PASS) {
                passed = true;
            } else {
                if (outcome != TestOutcome.SKIP) {
                    failed = true;
                    failMessage = failMessage == null ? found.message() : failMessage;
                }
                if (worst == null || rank(outcome) > rank(worst)) {
                    worst = outcome;
                    worstMessage = found.message();
                }
            }
            if (found.durationMs() != null) {
                durationMs = durationMs == null ? found.durationMs() : saturated(durationMs, found.durationMs());
            }
        }

        ResultLine result() {
            int tries = Math.min(attempts, MAX_ATTEMPTS);
            if (passed) {
                boolean flaky = failed;
                return new ResultLine(first.key(), null, TestOutcome.PASS, flaky, flaky ? Math.max(2, tries) : tries,
                        durationMs, flaky ? failMessage : null, first.line());
            }
            return new ResultLine(first.key(), null, worst, false, tries, durationMs, worstMessage, first.line());
        }

        private static long saturated(long a, long b) {
            long sum = a + b;
            return sum < 0 ? Long.MAX_VALUE : sum;
        }

        private static int rank(TestOutcome outcome) {
            return switch (outcome) {
                case ERROR -> 3;
                case FAIL -> 2;
                case SKIP -> 1;
                case PASS -> 0;
            };
        }
    }
}
