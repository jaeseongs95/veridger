// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.support.StoredResults;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.Sha256;

/** A read of more case ids than one statement takes answers as the reads of fewer do. */
@VeridgerKind("INT")
@DatabaseTest
class ManyCaseIdsTest {

    private static final Instant T0 = LedgerTestContext.START;
    /** More than one chunk of an IN list, and not every case that the milestone has. */
    private static final int ASKED = InLists.CHUNK_SIZE + 1;

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10812")
    @Test
    @DisplayName("the states, milestone links and counted results of more cases than one chunk are those of the asked cases only")
    void manyIdsAnswerAsFewDo() {
        Project project = seed.project();
        String pid = project.id().value();
        String code = project.code().value();
        String milestone = "ms-" + UUID.randomUUID();
        String run = code + "-TR-0001";
        String sha = Sha256.ofText("manifest").hex();
        TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        List<String> ids = IntStream.rangeClosed(1, ASKED + 1).mapToObj(n -> "%s-TC-MANUAL-%04d".formatted(code, n)).toList();
        ctx.txVoid(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, milestone, "1.0.0", "first");
            cases.insertCases(IntStream.range(0, ids.size()).mapToObj(i -> new TestCaseRepository.Case(ids.get(i), pid,
                    "MANUAL", i + 1, i + 1, "T" + i, null, "Manual check", "pre", null, "step", "expected", null, null,
                    TestCasePriority.P3, null, null, "manual:" + ids.get(i), null, null, null, TestCaseState.ACTIVE, 0,
                    Seed.ALICE.value(), T0, Seed.ALICE.value(), T0)).toList());
            TestRunRepository.Summary summary = runs.ensureSummary(pid, milestone);
            cases.linkCases(ids.stream().map(id -> new TestCaseRepository.MilestoneLink(pid, id, milestone, false,
                    summary.publishSeq(), Seed.ALICE.value(), T0)).toList());
            TestRunRepository.Run published = new TestRunRepository.Run(run, pid, milestone, 1, "rk", sha, "local",
                    TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                    Seed.ALICE.value(), T0, null, 0);
            runs.insertRun(published);
            runs.insertShard(run, 1, sha, ids.size(), Seed.ALICE.value(), T0);
            StoredResults.insert(ctx, run, ids.stream()
                    .map(id -> new TestRunRepository.Result(id, 1, TestOutcome.PASS, false, 1, null, null)).toList());
            long sequence = runs.nextPublishSeq(runs.summary(pid, milestone).orElseThrow());
            runs.publish(published, sequence, ids.size(), 0, 0, 0, 0, T0.plusSeconds(10));
            runs.applyRun(pid, milestone, published, sequence, T0.plusSeconds(10));
        });
        // every case but the last, and an id that no case has
        List<String> asked = new ArrayList<>(ids.subList(0, ASKED));
        asked.add(code + "-TC-MANUAL-9999");
        List<String> found = ids.subList(0, ASKED);

        assertThat(cases.states(pid, asked)).containsOnlyKeys(found).containsValue(TestCaseState.ACTIVE);
        assertThat(cases.states(seed.project().id().value(), asked)).as("the cases of another project").isEmpty();
        assertThat(cases.milestoneLinksAmong(pid, List.of(milestone), asked))
                .containsExactlyInAnyOrderElementsOf(cases.milestoneLinksAmong(pid, milestone, asked).values())
                .hasSize(ASKED);
        for (boolean includeCi : new boolean[] {true, false}) {
            Map<String, TestRunRepository.CaseState> states = runs.countedStatesAmong(pid, List.of(milestone), asked, includeCi)
                    .get(milestone);
            assertThat(states).containsOnlyKeys(found)
                    .containsExactlyInAnyOrderEntriesOf(runs.countedStatesAmong(pid, milestone, asked, includeCi));
        }
        assertThat(runs.runsAmong(List.of(run, run, code + "-TR-9999"))).containsOnlyKeys(run);
    }
}
