// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseKey;

/**
 * The one place where reported results become the rows of a run, for every way a run is sent: inline results of
 * {@link TestResultsOperation} and a file of results that {@link TestIngestService} reads. The cases are resolved and the rows
 * digested here, so the same results give the same rows and the same digests whichever way they came. Each caller turns a refused
 * result into its own error ({@link Resolution}); it opens no transaction (the caller's holds the reads).
 */
@Component
class TestResultRows {

    private final TestCaseRepository caseRepo;

    public TestResultRows(TestCaseRepository caseRepo) {
        this.caseRepo = caseRepo;
    }

    /** One reported result, as checked by its caller: the case named by id or by {@code test_ref}. */
    record Reported(@Nullable String caseId, @Nullable TestCaseKey testRef, TestOutcome outcome, boolean flaky,
            int attempts, @Nullable Long durationMs, @Nullable String message) {

        /** The case as the result names it: its id, or else its {@code test_ref}. */
        String ref() {
            return caseId != null ? caseId : Objects.requireNonNull(testRef).value();
        }
    }

    /** What the resolution of the reported results came to: every row, or the first result that is refused. */
    sealed interface Resolution {
    }

    /** Every result names an active case linked to the milestone, each case once: the rows in the order of their case ids. */
    record Resolved(List<TestRunRepository.Result> rows) implements Resolution {
    }

    /**
     * The result at {@code index} names no case of the project, a case that is not active, or a case not linked to the
     * milestone.
     */
    record NotInPlan(int index) implements Resolution {
    }

    /** The result at {@code index} names case {@code caseId}, which an earlier result named already (by id or by test_ref). */
    record ListedTwice(int index, String caseId) implements Resolution {
    }

    /**
     * Resolves {@code reported} against the cases of {@code project}: a {@code case_id} names a case of the project, a
     * {@code test_ref} the case whose {@code test_ref} is exactly that; the case is active and linked to {@code milestoneId}. The
     * results are checked in their order, and the first that is refused is the answer.
     */
    Resolution resolve(String project, String milestoneId, List<Reported> reported) {
        Map<String, TestCaseRepository.Case> byRef = new HashMap<>();
        List<String> hashes = reported.stream().filter(r -> r.caseId() == null)
                .map(r -> Objects.requireNonNull(r.testRef()).hash()).toList();
        caseRepo.casesByRefHash(project, hashes).values().forEach(c -> {
            if (c.testRef() != null) {
                byRef.put(c.testRef(), c);
            }
        });
        List<String> directIds = reported.stream().map(Reported::caseId).filter(Objects::nonNull).toList();
        Map<String, TestCaseRepository.Case> byId = directIds.isEmpty() ? Map.of() : caseRepo.cases(directIds);
        List<@Nullable String> resolvedIds = new ArrayList<>(reported.size());
        for (Reported r : reported) {
            String directId = r.caseId();
            String ref = directId != null ? null : Objects.requireNonNull(r.testRef()).value();
            TestCaseRepository.Case found = directId != null ? byId.get(directId) : byRef.get(ref);
            boolean ours = found != null && (directId != null ? Objects.equals(found.projectId(), project)
                    : Objects.equals(found.testRef(), ref));
            resolvedIds.add(ours && found.state() == TestCaseState.ACTIVE ? found.id() : null);
        }
        List<String> nonNullResolvedIds = resolvedIds.stream().filter(Objects::nonNull)
                .map(Objects::requireNonNull).distinct().toList();
        Map<String, TestCaseRepository.MilestoneLink> links = caseRepo.milestoneLinksAmong(project, milestoneId,
                nonNullResolvedIds);
        List<TestRunRepository.Result> rows = new ArrayList<>(reported.size());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < reported.size(); i++) {
            Reported r = reported.get(i);
            String id = resolvedIds.get(i);
            if (id == null || !links.containsKey(id)) {
                return new NotInPlan(i);
            }
            if (!seen.add(id)) {
                return new ListedTwice(i, id);
            }
            rows.add(new TestRunRepository.Result(id, 1, r.outcome(), r.flaky(), r.attempts(), r.durationMs(), r.message()));
        }
        rows.sort(Comparator.comparing(TestRunRepository.Result::caseId));
        return new Resolved(List.copyOf(rows));
    }

    /**
     * The digest of reported results and the environment, in the order given and with each case as the result names it, so the
     * same run sent again is recognized ({@code params_sha256} of an inline run). It is taken before the cases are resolved: it is
     * part of the request that the receipt of the operation key stores.
     *
     * <p>The runs that 17.0 stored carry a digest of another form, which joined the fields with separators and so could not tell
     * some different runs apart. Such a run is never taken for the run of a call: its {@code run_key} sent again is refused as
     * reused, and nothing is published a second time.
     */
    static String runDigest(List<Reported> reported, @Nullable String environment) {
        StringBuilder text = new StringBuilder();
        appendField(text, "environment");
        appendField(text, environment);
        appendField(text, Integer.toString(reported.size()));
        for (Reported r : reported) {
            row(text, r.ref(), r.outcome(), r.flaky(), r.attempts(), r.durationMs(), r.message());
        }
        return digest(text);
    }

    /** The digest of the rows of one shard, in their order and by case id ({@code payload_sha256} of a shard of a file). */
    static String shardDigest(List<TestRunRepository.Result> shard) {
        StringBuilder text = new StringBuilder();
        appendField(text, Integer.toString(shard.size()));
        for (TestRunRepository.Result r : shard) {
            row(text, r.caseId(), r.outcome(), r.flaky(), r.attempts(), r.durationMs(), r.message());
        }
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

    /** One result in the text of a digest, with each field encoded by its length. */
    private static void row(StringBuilder text, String ref, TestOutcome outcome, boolean flaky, int attempts,
            @Nullable Long durationMs, @Nullable String message) {
        appendField(text, ref);
        appendField(text, outcome.name());
        appendField(text, flaky ? "1" : "0");
        appendField(text, Integer.toString(attempts));
        appendField(text, durationMs == null ? null : Long.toString(durationMs));
        appendField(text, message);
    }
}
