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
 * <p>The parts are kept in the order of their gravity, the gravest first. {@code partCount} is the number of all parts: a file
 * tells of more than it lists when its line would grow too long. The files of one run that hold the same case are merged
 * ({@link #mergedWith}); the order in which they arrive does not change the result.
 *
 * @param attempts   how many times the parts were run in all
 * @param durationMs how long the parts took in all, when the files tell it
 * @param partCount  how many parts there are, those that are not listed included
 */
public record TestCaseResult(TestOutcome outcome, boolean flaky, int attempts, @PositiveOrZero @Nullable Long durationMs,
        @Nullable String message, int partCount, List<@Valid TestResultPart> parts) {

    /**
     * @throws IllegalArgumentException when a result that is no pass is flaky, a number is out of its range, there is no part, a
     *         part is given twice, or a part is graver than the result
     */
    public TestCaseResult {
        Objects.requireNonNull(outcome, "outcome");
        if (flaky && outcome != TestOutcome.PASS) {
            throw new IllegalArgumentException("only a pass can be flaky");
        }
        if (attempts < 1) {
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
        parts = parts.stream().sorted(TestResultPart.GRAVEST_FIRST).toList();
    }

    /** The result of a method that gave one result, in the environment {@code variant} when the file names one. */
    public static TestCaseResult single(@Nullable String variant, TestOutcome outcome, boolean flaky, int attempts,
            @Nullable Long durationMs, @Nullable String message) {
        return new TestCaseResult(outcome, flaky, attempts, durationMs, message, 1,
                List.of(new TestResultPart(variant, null, outcome, flaky, durationMs, message)));
    }

    /**
     * The result of the case when another file of the same run holds {@code other}. A part that both files name counts once, with
     * its graver result. The number of parts is exact when both results list all their parts, or when no part is in both files
     * (each file is of an environment of its own). Otherwise it is the most there can be: a part that is in both files and that
     * one of them does not list counts twice, as nothing tells that it is the same.
     */
    public TestCaseResult mergedWith(TestCaseResult other) {
        return merged(List.of(this, other));
    }

    /**
     * {@code results} merged as {@link #mergedWith} merges them one after the other, and built once, so that the time grows with
     * the number of parts and not with its square.
     *
     * @throws IllegalArgumentException when there is no result
     */
    public static TestCaseResult merged(List<TestCaseResult> results) {
        if (results.isEmpty()) {
            throw new IllegalArgumentException("there is no result to merge");
        }
        TestCaseResult first = results.getFirst();
        if (results.size() == 1) {
            return first;
        }
        Map<PartName, TestResultPart> parts = new LinkedHashMap<>();
        TestCaseResult graver = first;
        ResultGrade grade = ResultGrade.of(first.outcome, first.flaky);
        String message = first.message;
        long attempts = 0;
        @Nullable Long durationMs = null;
        long partCount = 0;
        for (TestCaseResult result : results) {
            ResultGrade own = ResultGrade.of(result.outcome, result.flaky);
            message = ResultGrade.message(grade, message, own, result.message);
            if (own.compareTo(grade) > 0) {
                graver = result;
                grade = own;
            }
            attempts = Math.min(Integer.MAX_VALUE, attempts + result.attempts);
            durationMs = sum(durationMs, result.durationMs);
            partCount += result.partCount;
            for (TestResultPart part : result.parts) {
                if (parts.merge(new PartName(part.variant(), part.name()), part, TestResultPart::mergedWith) != part) {
                    partCount--;
                }
            }
        }
        return new TestCaseResult(graver.outcome, graver.flaky, (int) attempts, durationMs, message,
                Math.clamp(partCount, 1, Integer.MAX_VALUE), List.copyOf(parts.values()));
    }

    /** What tells a part from the other parts of its case. */
    private record PartName(@Nullable String variant, @Nullable String name) {
    }

    /** The sum of two times, at most {@link Long#MAX_VALUE}; the other one when one is not told. */
    private static @Nullable Long sum(@Nullable Long first, @Nullable Long second) {
        if (first == null || second == null) {
            return first == null ? second : first;
        }
        return first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second;
    }
}
