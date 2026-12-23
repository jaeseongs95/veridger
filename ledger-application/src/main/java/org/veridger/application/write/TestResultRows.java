// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository.CaseResult;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.domain.value.Sha256;

/**
 * The one place where reported results are checked against the cases of a milestone and digested, for every way a run is sent:
 * inline results of {@link TestResultsOperation} and a file of results that {@link TestIngestService} reads. So the same results
 * give the same rows and the same digests whichever way they came. Each caller turns a refused result into its own error
 * ({@link Resolution}); it opens no transaction (the caller's holds the reads).
 */
@Component
class TestResultRows {

    private final TestCaseRepository caseRepo;

    public TestResultRows(TestCaseRepository caseRepo) {
        this.caseRepo = caseRepo;
    }

    /** What the check of the reported results came to: every result, or the first one that is refused. */
    sealed interface Resolution {
    }

    /** Every result names an active case that is on in the milestone, each case once: the results in the order of their case ids. */
    record Resolved(List<CaseResult> rows) implements Resolution {
    }

    /**
     * The result at {@code index} names no case of the project, a case that is not active, or a case that is not linked to the
     * milestone or is switched off there.
     */
    record NotInPlan(int index) implements Resolution {
    }

    /** The result at {@code index} names case {@code caseId}, which an earlier result named already. */
    record ListedTwice(int index, String caseId) implements Resolution {
    }

    /**
     * Checks that every result of {@code reported} names a case of {@code project} that is active, linked to
     * {@code milestoneId} and switched on there. The results are checked in their order, and the first that is refused is the answer.
     */
    Resolution resolve(String project, String milestoneId, List<CaseResult> reported) {
        List<String> ids = reported.stream().map(CaseResult::caseId).distinct().toList();
        Map<String, TestCaseRepository.Case> cases = caseRepo.casesOfProject(project, ids);
        Map<String, TestCaseRepository.MilestoneLink> links = caseRepo.milestoneLinksAmong(project, milestoneId, ids);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < reported.size(); i++) {
            String id = reported.get(i).caseId();
            TestCaseRepository.Case found = cases.get(id);
            TestCaseRepository.MilestoneLink link = links.get(id);
            if (found == null || found.state() != TestCaseState.ACTIVE || link == null || link.disabled()) {
                return new NotInPlan(i);
            }
            if (!seen.add(id)) {
                return new ListedTwice(i, id);
            }
        }
        List<CaseResult> rows = new ArrayList<>(reported);
        rows.sort(Comparator.comparing(CaseResult::caseId));
        return new Resolved(List.copyOf(rows));
    }

    /**
     * The digest of reported results and the environment, in the order given, so the same run sent again is recognized
     * ({@code params_sha256} of an inline run). It is taken before the cases are checked: it is part of the request that the
     * receipt of the operation key stores.
     *
     * <p>A run that an earlier release stored carries a digest of another form. Such a run is never taken for the run of a call:
     * its {@code run_key} sent again is refused as reused, and nothing is published a second time.
     */
    static String runDigest(List<CaseResult> reported, @Nullable String environment) {
        StringBuilder text = new StringBuilder();
        appendField(text, "environment");
        appendField(text, environment);
        rows(text, reported);
        return digest(text);
    }

    /** The digest of the results of one shard, in their order ({@code payload_sha256} of a shard of a file). */
    static String shardDigest(List<CaseResult> shard) {
        StringBuilder text = new StringBuilder();
        rows(text, shard);
        return digest(text);
    }

    /**
     * The digest of a text of {@link #appendField fields}. It covers the UTF-16 code units, the unit of the length prefixes: UTF-8
     * writes every half of a surrogate pair that stands alone as the same replacement, so two texts would share a digest.
     */
    static String digest(StringBuilder text) {
        ByteBuffer units = ByteBuffer.allocate(text.length() * Character.BYTES);
        units.asCharBuffer().put(text.toString());
        return Sha256.ofBytes(units.array()).hex();
    }

    /** Appends one field with its length prefix so separators inside values cannot collide across field boundaries. */
    static void appendField(StringBuilder text, @Nullable String value) {
        if (value == null) {
            text.append("null;");
        } else {
            text.append(value.length()).append(':').append(value).append(';');
        }
    }

    /** The results in the text of a digest, each with its parts, with each field encoded by its length. */
    private static void rows(StringBuilder text, List<CaseResult> results) {
        appendField(text, Integer.toString(results.size()));
        for (CaseResult row : results) {
            TestCaseResult result = row.result();
            appendField(text, row.caseId());
            appendField(text, result.outcome().name());
            appendField(text, result.flaky() ? "1" : "0");
            appendField(text, Integer.toString(result.attempts()));
            appendField(text, millis(result.durationMs()));
            appendField(text, result.message());
            appendField(text, Integer.toString(result.partCount()));
            appendField(text, Integer.toString(result.parts().size()));
            for (TestResultPart part : result.parts()) {
                appendField(text, part.variant());
                appendField(text, part.name());
                appendField(text, part.outcome().name());
                appendField(text, part.flaky() ? "1" : "0");
                appendField(text, millis(part.durationMs()));
                appendField(text, part.message());
            }
        }
    }

    private static @Nullable String millis(@Nullable Long durationMs) {
        return durationMs == null ? null : Long.toString(durationMs);
    }
}
