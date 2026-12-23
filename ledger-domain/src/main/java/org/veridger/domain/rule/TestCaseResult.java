// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The result of one test case in one run, and the parts that its test method gave ({@link TestResultPart}). Any error makes it an
 * error, else any failure a failure, else any pass a pass; when every part was skipped it is skipped. Only the retry of one part
 * makes a pass flaky: the pass of one part never hides the failure of another.
 *
 * <p>At most {@link #MAX_PARTS} parts are kept, the gravest first, and {@code partCount} is the number of all parts. The files of
 * one run that hold the same case are merged ({@link #mergedWith}); the order in which they arrive changes neither the result nor
 * the parts that are kept.
 *
 * @param attempts   how many times the parts were run in all, at most {@link #MAX_ATTEMPTS}
 * @param durationMs how long the parts took in all, when the files tell it
 * @param partCount  how many parts there are, those that are not kept included
 */
public record TestCaseResult(TestOutcome outcome, boolean flaky, int attempts, @PositiveOrZero @Nullable Long durationMs,
        @Nullable String message, int partCount, List<@Valid TestResultPart> parts) {

    /** The most parts of a case that are kept for one run. */
    public static final int MAX_PARTS = 200;

    /** The most attempts that are counted. */
    public static final int MAX_ATTEMPTS = 100;

    /**
     * @throws IllegalArgumentException when a result that is no pass is flaky, a number is out of its range, there is no part, a
     *         part is given twice, or a part is graver than the result
     */
    public TestCaseResult {
        Objects.requireNonNull(outcome, "outcome");
        if (flaky && outcome != TestOutcome.PASS) {
            throw new IllegalArgumentException("only a pass can be flaky");
        }
        if (attempts < 1 || attempts > MAX_ATTEMPTS) {
            throw new IllegalArgumentException("attempts out of range: " + attempts);
        }
        if (parts.isEmpty() || partCount < parts.size()) {
            throw new IllegalArgumentException("a result has at least one part and counts every part: " + partCount);
        }
        if (parts.stream().map(TestResultPart::key).distinct().count() != parts.size()) {
            throw new IllegalArgumentException("a part is given twice");
        }
        ResultGrade grade = ResultGrade.of(outcome, flaky);
        if (parts.stream().anyMatch(part -> part.grade().compareTo(grade) > 0)) {
            throw new IllegalArgumentException("a part is graver than the result of its case");
        }
        parts = parts.stream().sorted(TestResultPart.GRAVEST_FIRST).limit(MAX_PARTS).toList();
    }

    /** The result of a method that gave one result, in the environment {@code variant} when the file names one. */
    public static TestCaseResult single(@Nullable String variant, TestOutcome outcome, boolean flaky, int attempts,
            @Nullable Long durationMs, @Nullable String message) {
        return new TestCaseResult(outcome, flaky, attempts, durationMs, message, 1,
                List.of(new TestResultPart(variant, null, outcome, flaky, durationMs, message)));
    }

    /**
     * The result of the case when another file of the same run holds {@code other}. A part that both files name counts once, with
     * its graver result. The number of parts is exact when both results keep all their parts, or when no part is in both files
     * (each file is of an environment of its own). Otherwise it is the most there can be: a part that is in both files and that
     * one of them does not keep counts twice, as nothing tells that it is the same.
     */
    public TestCaseResult mergedWith(TestCaseResult other) {
        Map<String, TestResultPart> merged = new LinkedHashMap<>();
        parts.forEach(part -> merged.put(part.key(), part));
        other.parts.forEach(part -> merged.merge(part.key(), part, TestResultPart::mergedWith));
        int inBoth = parts.size() + other.parts.size() - merged.size();
        ResultGrade grade = ResultGrade.of(outcome, flaky);
        ResultGrade otherGrade = ResultGrade.of(other.outcome, other.flaky);
        TestCaseResult graver = grade.compareTo(otherGrade) >= 0 ? this : other;
        return new TestCaseResult(graver.outcome, graver.flaky, Math.min(MAX_ATTEMPTS, attempts + other.attempts),
                sum(durationMs, other.durationMs), ResultGrade.message(grade, message, otherGrade, other.message),
                Math.clamp((long) partCount + other.partCount - inBoth, 1, Integer.MAX_VALUE), List.copyOf(merged.values()));
    }

    /** The sum of two times, at most {@link Long#MAX_VALUE}; the other one when one is not told. */
    private static @Nullable Long sum(@Nullable Long first, @Nullable Long second) {
        if (first == null || second == null) {
            return first == null ? second : first;
        }
        return first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second;
    }
}
