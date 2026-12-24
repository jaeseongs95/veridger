// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.Sha256;

/**
 * The first sync of a large suite writes its cases and links and reads them back in the same transaction, before any
 * statistics of the planner know the new rows. Each chunk of the read by ids stays an index read of its own ids, at the
 * largest number of cases one sync may hold. It runs as the application account, as the server does: the refresh of the
 * statistics needs a right that the owner of the tables has anyway.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class TestCaseBulkPlanTest {

    private static final Logger LOG = LoggerFactory.getLogger(TestCaseBulkPlanTest.class);
    private static final Instant T0 = Instant.parse("2026-12-21T00:00:00Z");
    /** The largest number of cases of one sync (the limit of a file of cases). */
    private static final int CASES = 100_000;
    /**
     * The time the read may take: a few seconds when each chunk reads its own rows; without the statistics of the new rows
     * every chunk read the whole project again and the read took minutes (measured: 3 minutes 20 seconds).
     */
    private static final Duration READ_BUDGET = Duration.ofSeconds(60);
    private static final Pattern BUFFERS = Pattern.compile("Buffers: shared hit=(\\d+)(?: read=(\\d+))?");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9961")
    @Test
    @DisplayName("TCM-BULK-01: after the first sync of 100,000 cases, each chunk of the read of the enabled cases of the milestone in the same transaction reads its own rows and not the project's")
    void theReadAfterALargeFirstSyncReadsOnlyItsOwnRows() {
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
            readAfterALargeFirstSync(ctx);
        }
    }

    private static void readAfterALargeFirstSync(LedgerTestContext ctx) {
        Project project = new Seed(ctx).project();
        String pid = project.id().value();
        String code = project.code().value();
        String msId = "ms-" + UUID.randomUUID().toString().substring(0, 8);
        TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
        JdbcClient jdbc = ctx.bean(JdbcClient.class);

        ctx.txVoid(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, msId, "1.0", "first");
            List<TestCaseRepository.Case> added = new ArrayList<>(CASES);
            List<TestCaseRepository.MilestoneLink> links = new ArrayList<>(CASES);
            for (int i = 1; i <= CASES; i++) {
                String id = code + "-TC-UNIT-" + String.format("%06d", i);
                String ref = "pkg.Bulk.t" + i + "()";
                String hash = Sha256.ofText(ref).hex();
                added.add(new TestCaseRepository.Case(id, pid, "UNIT", i, i, "Case " + i, "Verify case " + i, null,
                        null, null, null, null, null, null, ref, hash, hash, "junit5", null, null, TestCaseState.ACTIVE, 0,
                        Seed.ALICE.value(), T0, Seed.ALICE.value(), T0));
                links.add(new TestCaseRepository.MilestoneLink(pid, id, msId, false, 0, Seed.ALICE.value(), T0));
            }
            cases.insertCases(added);
            cases.linkCases(links);

            ctx.spy().clear();
            long started = System.nanoTime();
            assertThat(cases.enabledCasesOfMilestone(pid, msId)).hasSize(CASES);
            Duration took = Duration.ofNanos(System.nanoTime() - started);
            LOG.info("enabled cases of 100,000 read in {} ms", took.toMillis());
            assertThat(took).as("the read of the enabled cases of a milestone of %d cases", CASES)
                    .isLessThan(READ_BUDGET);
            String chunk = ctx.spy().statements().stream().filter(s -> s.startsWith("SELECT ")
                    && s.contains("FROM test_case WHERE project_id = ? AND id IN (")).findFirst().orElseThrow();
            List<Object> params = new ArrayList<>();
            params.add(pid);
            int ids = (int) chunk.chars().filter(c -> c == '?').count() - 2;
            for (int i = 1; i <= ids; i++) {
                params.add(code + "-TC-UNIT-" + String.format("%06d", CASES / 2 + i));
            }
            params.add(TestCaseState.ACTIVE.token());
            JdbcClient.StatementSpec explain = jdbc.sql("EXPLAIN (ANALYZE, BUFFERS) " + chunk);
            for (int i = 0; i < params.size(); i++) {
                explain = explain.param(i + 1, params.get(i));
            }
            List<String> plan = explain.query((rs, _) -> rs.getString(1)).list();
            LOG.info("EXPLAIN (ANALYZE, BUFFERS) of one chunk of {} ids:\n{}", ids, String.join("\n", plan));
            assertThat(rootBuffers(plan)).as("a chunk of %d ids reads about its own rows, not the %d rows of the project",
                    ids, CASES).isLessThan(ids * 10L);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9962")
    @Test
    @DisplayName("an update of a case reads that case and not its project, also in the transaction that inserted the cases in writes too small to refresh the statistics")
    void anUpdateReadsOnlyItsCase() {
        int size = PlannerStatistics.LARGE_WRITE / 5;
        int writes = 10;
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
            Project project = new Seed(ctx).project();
            TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
            JdbcClient jdbc = ctx.bean(JdbcClient.class);
            ctx.txVoid(() -> {
                List<TestCaseRepository.Case> last = List.of();
                for (int write = 0; write < writes; write++) {
                    last = manualCases(project, write * size + 1, size);
                    cases.insertCases(last);
                }
                long before = fetchedCases(jdbc);
                last.forEach(c -> assertThat(cases.updateCase(c, 0)).isTrue());
                assertThat(fetchedCases(jdbc) - before).as("rows of test_case read for %d updates among %d cases", size,
                        size * writes).isLessThanOrEqualTo(2L * size);
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9963")
    @Test
    @DisplayName("the scope candidates of a milestone are found by one read of the cases of the project, also when the statistics know the other projects and not the new one")
    void scopeCandidatesReadTheCasesOfTheProjectOnce() {
        int size = PlannerStatistics.LARGE_WRITE / 5;
        int writes = 10;
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
            Seed seed = new Seed(ctx);
            TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
            JdbcClient jdbc = ctx.bean(JdbcClient.class);
            for (int other = 0; other < 3; other++) {
                Project known = seed.project();
                ctx.txVoid(() -> addLinked(ctx, known, 1, 2 * PlannerStatistics.LARGE_WRITE));
            }
            Project added = seed.project();
            ctx.txVoid(() -> {
                for (int write = 0; write < writes; write++) {
                    addLinked(ctx, added, write * size + 1, size);
                }
                String project = added.id().value();
                long before = readCases(jdbc);
                assertThat(cases.scopeCandidatesOfMilestone(project, "ms-" + project)).hasSize(size * writes);
                assertThat(readCases(jdbc) - before).as("rows of test_case read for %d cases", size * writes)
                        .isLessThanOrEqualTo((long) size * writes);
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9964")
    @Test
    @DisplayName("the scope candidates of a tag are found by the cases that carry it and not by those of the project, in the transaction that inserted the cases, their links and their tags in writes too small to refresh the statistics")
    void scopeCandidatesOfATagReadTheCasesOfTheTag() {
        int size = PlannerStatistics.LARGE_WRITE / 5;
        int writes = 10;
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
            Seed seed = new Seed(ctx);
            TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
            JdbcClient jdbc = ctx.bean(JdbcClient.class);
            for (int other = 0; other < 3; other++) {
                Project known = seed.project();
                ctx.txVoid(() -> {
                    addLinked(ctx, known, 1, 2 * PlannerStatistics.LARGE_WRITE);
                    tag(ctx, known, 2 * PlannerStatistics.LARGE_WRITE, 1);
                });
            }
            Project added = seed.project();
            ctx.txVoid(() -> {
                for (int write = 0; write < writes; write++) {
                    addLinked(ctx, added, write * size + 1, size);
                }
                tag(ctx, added, size * writes, 10);
                String project = added.id().value();
                int tagged = size * writes / 10;
                long before = readCases(jdbc);
                assertThat(cases.scopeCandidatesOfRule(project, "ms-" + project, TestPatternKind.TAG, "BULK")).hasSize(tagged);
                assertThat(readCases(jdbc) - before).as("rows of test_case read for %d cases of the tag among %d", tagged,
                        size * writes).isLessThanOrEqualTo(2L * tagged);
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9965")
    @Test
    @DisplayName("the scope candidate of one case is found by that case and not by those of the project, in the transaction that inserted the cases and their links in writes too small to refresh the statistics")
    void theScopeCandidateOfOneCaseReadsThatCase() {
        int size = PlannerStatistics.LARGE_WRITE / 5;
        int writes = 10;
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
            Seed seed = new Seed(ctx);
            TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
            JdbcClient jdbc = ctx.bean(JdbcClient.class);
            Project known = seed.project();
            ctx.txVoid(() -> addLinked(ctx, known, 1, 2 * PlannerStatistics.LARGE_WRITE));
            Project added = seed.project();
            ctx.txVoid(() -> {
                for (int write = 0; write < writes; write++) {
                    addLinked(ctx, added, write * size + 1, size);
                }
                String project = added.id().value();
                String wanted = added.code().value() + "-TC-UNIT-" + String.format("%06d", size * writes / 2);
                long before = readCases(jdbc);
                assertThat(cases.scopeCandidatesOfRule(project, "ms-" + project, TestPatternKind.CASE, wanted))
                        .singleElement().satisfies(candidate -> assertThat(candidate.id()).isEqualTo(wanted));
                assertThat(readCases(jdbc) - before).as("rows of test_case read for one case among %d", size * writes)
                        .isLessThanOrEqualTo(2);
            });
        }
    }

    /** Gives a new tag to every {@code step}th case of the project, from number 1 to the last one. */
    private static void tag(LedgerTestContext ctx, Project project, int last, int step) {
        String pid = project.id().value();
        TestTagRepository tags = ctx.bean(TestTagRepository.class);
        tags.insert(new TestTagRepository.Tag(pid, "BULK", "bulk", TestTagState.ACTIVE, 0, Seed.ALICE.value(), T0));
        List<TestTagRepository.CaseTag> links = new ArrayList<>();
        for (int i = 1; i <= last; i += step) {
            links.add(new TestTagRepository.CaseTag(pid, project.code().value() + "-TC-UNIT-" + String.format("%06d", i), "BULK"));
        }
        tags.attach(links);
    }

    /** Adds cases to the milestone of the project, which the first cases make. */
    private static void addLinked(LedgerTestContext ctx, Project project, int from, int count) {
        String pid = project.id().value();
        TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
        if (from == 1) {
            ctx.bean(MilestoneRepository.class).insert(pid, "ms-" + pid, "1.0", "first");
        }
        List<TestCaseRepository.Case> added = manualCases(project, from, count);
        cases.insertCases(added);
        cases.linkCases(added.stream().map(c -> new TestCaseRepository.MilestoneLink(pid, c.id(), "ms-" + pid, false, 0,
                Seed.ALICE.value(), T0)).toList());
    }

    /** The rows of test_case that the current transaction has read, by an index or in the order of the table. */
    private static long readCases(JdbcClient jdbc) {
        return jdbc.sql("SELECT COALESCE(idx_tup_fetch, 0) + seq_tup_read FROM pg_stat_xact_user_tables WHERE relname = 'test_case'")
                .query(Long.class).single();
    }

    private static List<TestCaseRepository.Case> manualCases(Project project, int from, int count) {
        List<TestCaseRepository.Case> out = new ArrayList<>(count);
        for (int i = from; i < from + count; i++) {
            String id = project.code().value() + "-TC-UNIT-" + String.format("%06d", i);
            out.add(new TestCaseRepository.Case(id, project.id().value(), "UNIT", i, i, "Case " + i, "Verify case " + i, null,
                    null, null, null, null, null, null, null, null, "manual:" + id, null, null, null, TestCaseState.ACTIVE,
                    0, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0));
        }
        return out;
    }

    /** The rows of test_case that the index scans of the current transaction have read. */
    private static long fetchedCases(JdbcClient jdbc) {
        return jdbc.sql("SELECT idx_tup_fetch FROM pg_stat_xact_user_tables WHERE relname = 'test_case'")
                .query(Long.class).single();
    }

    private static long rootBuffers(List<String> plan) {
        for (String line : plan) {
            Matcher m = BUFFERS.matcher(line);
            if (m.find()) {
                return Long.parseLong(m.group(1)) + (m.group(2) == null ? 0L : Long.parseLong(m.group(2)));
            }
        }
        throw new AssertionError("no Buffers line in the plan:\n" + String.join("\n", plan));
    }
}
