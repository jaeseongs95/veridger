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
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.value.Sha256;

/**
 * The first sync of a large suite writes its cases and links and reads them back in the same transaction, before any
 * statistics of the planner know the new rows. Each chunk of the read by ids stays an index read of its own ids, at the
 * largest number of cases one sync may hold. It runs as the application account, as the server does: the refresh of the
 * statistics needs a right that the owner of the tables has anyway.
 */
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
                        null, null, null, null, null, null, ref, hash, hash, "junit5", null, null, null, TestCaseState.ACTIVE, 0,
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
