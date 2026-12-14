// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPlanChange;
import org.veridger.domain.rule.TestPlanState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.Sha256;

@DatabaseTest
class TestRepositoriesBoundaryTest {

    private static final Instant T0 = LedgerTestContext.START;

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    @Test
    void testPlanRunScopeWaiverIngestAndHeadPinRepositoriesCoverAllQueryAndGuardBranches() {
        Project project = seed.project();
        String pid = project.id().value();
        String code = project.code().value();
        String msId = "ms-" + UUID.randomUUID().toString().substring(0, 8);
        String msId2 = "ms2-" + UUID.randomUUID().toString().substring(0, 8);
        ctx.tx(() -> {
            MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
            milestones.insert(pid, msId, "1.0.0", "first");
            milestones.insert(pid, msId2, "2.0.0", "second");
            return null;
        });

        TestPlanRepository plans = ctx.bean(TestPlanRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        TestScopeRepository scopes = ctx.bean(TestScopeRepository.class);
        TestWaiverRepository waivers = ctx.bean(TestWaiverRepository.class);
        TestIngestRepository ingests = ctx.bean(TestIngestRepository.class);
        TestPlanHeadPin headPin = ctx.bean(TestPlanHeadPin.class);

        String c1 = code + "-TC-000001";
        String c2 = code + "-TC-000002";
        String c3 = code + "-TC-000003";
        String c4 = code + "-TC-000004";
        String rev1 = code + "-TP-0001";
        String rev2 = code + "-TP-0002";
        String sha = Sha256.ofText("manifest").hex();

        ctx.tx(() -> {
            plans.insertCases(List.of(
                    new TestPlanRepository.Case(c1, pid, 1, "pkg.A.t1()", Sha256.ofText("pkg.A.t1()").hex(),
                            "junit5", "T1", "src/A.java", "smoke", rev1, TestCaseState.ACTIVE, Seed.ALICE.value(), T0),
                    new TestPlanRepository.Case(c2, pid, 2, "pkg.A.t2()", Sha256.ofText("pkg.A.t2()").hex(),
                            "junit5", "T2", "src/A.java", null, rev1, TestCaseState.ACTIVE, Seed.ALICE.value(), T0),
                    new TestPlanRepository.Case(c3, pid, 3, "pkg.A.t3()", Sha256.ofText("pkg.A.t3()").hex(),
                            "pytest", "T3", "src/A.py", null, rev1, TestCaseState.RETIRED, Seed.ALICE.value(), T0),
                    new TestPlanRepository.Case(c4, pid, 4, "pkg.A.t4()", Sha256.ofText("pkg.A.t4()").hex(),
                            "junit5", "T4", "src/A.java", null, rev2, TestCaseState.ACTIVE, Seed.ALICE.value(), T0)));
            plans.insertRevision(new TestPlanRepository.Revision(rev1, pid, msId, 1, null, sha, "ref1",
                    3, 3, 0, 0, 1, TestPlanState.PUBLISHED, null, Seed.ALICE.value(), T0));
            plans.insertMembers(rev1, List.of(
                    new TestPlanRepository.Member(c1, false),
                    new TestPlanRepository.Member(c2, false),
                    new TestPlanRepository.Member(c3, true)));
            plans.insertRevision(new TestPlanRepository.Revision(rev2, pid, msId, 2, rev1, sha, "ref2",
                    3, 1, 0, 1, 1, TestPlanState.PUBLISHED, null, Seed.ALICE.value(), T0.plusSeconds(5)));
            plans.insertMembers(rev2, List.of(
                    new TestPlanRepository.Member(c1, false),
                    new TestPlanRepository.Member(c2, false),
                    new TestPlanRepository.Member(c3, true),
                    new TestPlanRepository.Member(c4, false)));
            plans.insertDiffs(rev2, List.of(new TestPlanRepository.Diff(c4, TestPlanChange.ADDED)));
            plans.insertAliases(pid, rev2, List.of(new TestPlanRepository.Alias(c1, c4)));
            TestPlanRepository.Head h0 = plans.headOrCreate(pid, msId);
            plans.moveHead(h0, rev2);
            return null;
        });

        // TestPlanRepository uncovered methods & branches:
        assertThat(plans.casePage(pid, "pkg", TestCaseState.RETIRED, "pytest", 0, 10))
                .extracting(TestPlanRepository.Case::id)
                .containsExactly(c3);
        assertThat(plans.findCase(pid, c1)).isPresent();
        assertThat(plans.findCase(pid, code + "-TC-999999")).isEmpty();
        assertThat(plans.revisions(pid, msId, 5)).extracting(TestPlanRepository.Revision::id).containsExactly(rev2, rev1);
        assertThat(plans.membersAmong(rev2, List.of(c1, c3))).containsEntry(c3, new TestPlanRepository.Member(c3, true));
        assertThat(plans.aliasesOf(pid, List.of(c1))).containsEntry(c1, c4);
        assertThat(plans.aliasesByCase(pid, c4)).singleElement()
                .satisfies(a -> assertThat(a.oldCaseId()).isEqualTo(c1));
        assertThat(plans.caseMilestones(pid, c3)).singleElement().satisfies(cm -> assertThat(cm.disabled()).isTrue());
        assertThat(TestPlanRepository.ids(plans.casePage(pid, null, null, null, 0, 10)))
                .containsExactly(c1, c2, c3, c4);

        // Head stale version guards on moveHead and nextPublishSeq, plus TestPlanHeadPin true/false.
        TestPlanRepository.Head currentHead = plans.head(pid, msId).orElseThrow();
        TestPlanRepository.Head staleHead = new TestPlanRepository.Head(pid, msId, rev2, currentHead.headSeq(),
                currentHead.publishSeq(), currentHead.version() + 99);
        assertThatThrownBy(() -> ctx.tx(() -> plans.moveHead(staleHead, rev1))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ctx.tx(() -> plans.nextPublishSeq(staleHead))).isInstanceOf(IllegalStateException.class);
        assertThat(ctx.tx(() -> headPin.pin(pid, msId))).isTrue();
        assertThat(ctx.tx(() -> headPin.pin(pid, "no-such-ms"))).isFalse();

        // TestRunRepository uncovered methods & branches + static SQL flakyInWindow (both includeCi=true and includeCi=false!).
        String runLocal = code + "-TR-0001";
        String runCi = code + "-TR-0002";
        String runFailed = code + "-TR-0003";
        String runOpen = code + "-TR-0004";
        ctx.tx(() -> {
            TestRunRepository.Run r1 = new TestRunRepository.Run(runLocal, pid, msId, 1, rev2, "rk-local", sha, "local",
                    TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                    Seed.ALICE.value(), T0, null, 0);
            runs.insertRun(r1);
            assertThat(runs.insertShard(runLocal, 1, sha, 2, Seed.ALICE.value(), T0)).isTrue();
            assertThat(runs.insertShard(runLocal, 1, sha, 2, Seed.ALICE.value(), T0)).isFalse();
            List<TestRunRepository.Result> r1Results = List.of(
                    new TestRunRepository.Result(c1, 1, TestOutcome.PASS, true, 2, null, null),
                    new TestRunRepository.Result(c2, 1, TestOutcome.FAIL, false, 1, 15L, "boom"));
            runs.insertResults(runLocal, r1Results);
            long seq1 = plans.nextPublishSeq(plans.head(pid, msId).orElseThrow());
            runs.publish(r1, seq1, 1, 1, 0, 0, 1, T0.plusSeconds(10));
            runs.applyResults(pid, msId, r1, r1Results, seq1, T0.plusSeconds(10));

            // Second run (CI) updates c1 (higher publishSeq) and skips stale publishSeq when re-applied with older seq.
            TestRunRepository.Run r2 = new TestRunRepository.Run(runCi, pid, msId, 2, rev2, "rk-ci", sha, "ci",
                    TestRunSource.CI, "sub", "ref", "sha", 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                    "ci:1", T0.plusSeconds(20), null, 0);
            runs.insertRun(r2);
            List<TestRunRepository.Result> r2Results = List.of(
                    new TestRunRepository.Result(c1, 1, TestOutcome.PASS, true, 2, 12L, null));
            runs.insertResults(runCi, r2Results);
            long seq2 = plans.nextPublishSeq(plans.head(pid, msId).orElseThrow());
            runs.publish(r2, seq2, 1, 0, 0, 0, 1, T0.plusSeconds(25));
            runs.applyResults(pid, msId, r2, r2Results, seq2, T0.plusSeconds(25));
            // Applying with an older seq skips update branch cleanly.
            runs.applyResults(pid, msId, r1, r1Results, seq1, T0.plusSeconds(10));

            // FAILED_IMPORT run with 0 shards -> reopen succeeds; OPEN run -> unfinishedBefore finds it.
            TestRunRepository.Run r3 = new TestRunRepository.Run(runFailed, pid, msId, 3, rev2, "rk-fail", sha, "env",
                    TestRunSource.LOCAL, null, null, null, 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0,
                    Seed.ALICE.value(), T0.plusSeconds(30), null, 0);
            runs.insertRun(r3);
            assertThat(runs.reopen(r3, rev2, sha, "env2")).isTrue();
            assertThat(runs.reopen(r3, rev2, sha, "env2")).isFalse();

            TestRunRepository.Run r4 = new TestRunRepository.Run(runOpen, pid, msId, 4, rev2, "rk-open", sha, "env",
                    TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                    Seed.ALICE.value(), T0.plusSeconds(40), null, 0);
            runs.insertRun(r4);
            runs.putSummary(new TestRunRepository.Summary(pid, msId, rev2, 3, 1, 1, 1, 0, seq2));
            return null;
        });

        // Verify TestRunRepository read & guard methods:
        assertThat(runs.runs(pid, msId, 10)).hasSize(4);
        assertThat(runs.results(runLocal)).hasSize(2).anySatisfy(r -> {
            assertThat(r.flaky()).isTrue();
            assertThat(r.durationMs()).isNull();
        });
        assertThat(runs.tally(runLocal).flaky()).isEqualTo(1);
        assertThat(runs.unfinishedBefore(T0.plusSeconds(50), 10)).extracting(TestRunRepository.Run::id)
                .contains(runFailed, runOpen);
        assertThat(runs.countedStates(pid, msId, rev2, currentHead.headSeq())).containsKeys(c1, c2);
        assertThat(runs.countedStatesAmong(pid, msId, rev2, currentHead.headSeq(), List.of(c1, c2))).containsKeys(c1, c2);
        // flakyInWindow: with includeCi=true -> 2 flaky runs (LOCAL + CI); with includeCi=false -> 1 flaky run (LOCAL only)!
        assertThat(runs.flakyInWindow(pid, msId, rev2, currentHead.headSeq(), List.of(c1), 5)).containsEntry(c1, 2);
        assertThat(runs.flakyInWindow(pid, msId, rev2, currentHead.headSeq(), List.of(c1), 5, false)).containsEntry(c1, 1);
        assertThat(runs.summaries(pid)).containsKey(msId);
        assertThat(runs.caseResults(pid, msId, c1, 5)).hasSize(2);

        // unmetCandidatesPage returns c1 (flaky PASS), c2 (FAIL), c4 (NOT_RUN / outcome=null), skipping disabled c3.
        List<TestPlanRepository.UnmetCandidate> unmet = plans.unmetCandidatesPage(pid, msId, rev2,
                currentHead.headSeq(), "", 10);
        assertThat(unmet).extracting(TestPlanRepository.UnmetCandidate::caseId, TestPlanRepository.UnmetCandidate::outcome)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(c1, TestOutcome.PASS),
                        org.assertj.core.groups.Tuple.tuple(c2, TestOutcome.FAIL),
                        org.assertj.core.groups.Tuple.tuple(c4, null));

        // Guard exceptions on publish, move, reopen:
        TestRunRepository.Run loadedOpen = runs.run(runOpen).orElseThrow();
        TestRunRepository.Run staleOpen = new TestRunRepository.Run(runOpen, pid, msId, 4, rev2, "rk-open", sha, "env",
                TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                Seed.ALICE.value(), T0.plusSeconds(40), null, 99);
        assertThatThrownBy(() -> ctx.tx(() -> {
            runs.publish(staleOpen, 999L, 0, 0, 0, 0, 0, T0);
            return null;
        })).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> runs.move(loadedOpen, TestRunState.PUBLISHED, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ctx.tx(() -> runs.move(staleOpen, TestRunState.ABANDONED, 1))).isFalse();
        assertThatThrownBy(() -> runs.reopen(loadedOpen, rev2, sha, null))
                .isInstanceOf(IllegalArgumentException.class);

        // TestScopeRepository uncovered methods:
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner("ISSUE", code + "-I-0001");
        ctx.tx(() -> {
            scopes.replaceMembers(owner, pid, msId, rev2, List.of(c1, c2));
            return null;
        });
        assertThat(scopes.memberCount(owner)).isEqualTo(2);
        assertThat(scopes.memberPage(owner, "", 1)).containsExactly(c1);
        assertThat(scopes.memberPage(owner, c1, 5)).containsExactly(c2);
        assertThat(ctx.tx(() -> scopes.deleteSelector(owner, 999))).isFalse();
        ctx.tx(() -> {
            scopes.replaceMembers(owner, pid, msId, null, List.of(c1));
            return null;
        });
        assertThat(scopes.memberCount(owner)).isZero();

        // TestWaiverRepository uncovered methods (keyset pagination with beforeAt + beforeId, decide false on stale version):
        String w1 = UUID.randomUUID().toString();
        String w2 = UUID.randomUUID().toString();
        ctx.tx(() -> {
            waivers.insert(new TestWaiverRepository.Waiver(w1, pid, msId, c1, rev2, TestWaiverKind.FLAKY, "r1",
                    TestWaiverState.REQUESTED, Seed.ALICE.value(), T0, null, null, null, 0));
            waivers.insert(new TestWaiverRepository.Waiver(w2, pid, msId, c2, rev2, TestWaiverKind.FLAKY, "r2",
                    TestWaiverState.REQUESTED, Seed.ALICE.value(), T0.plusSeconds(10), null, null, null, 0));
            return null;
        });
        assertThat(waivers.waiverPage(pid, msId, TestWaiverState.REQUESTED, T0.plusSeconds(10), w2, 10))
                .extracting(TestWaiverRepository.Waiver::id).containsExactly(w1);
        assertThat(ctx.tx(() -> waivers.decide(w1, 99L, TestWaiverState.APPROVED, Seed.BOB.value(), T0, "stale"))).isFalse();

        // TestIngestRepository uncovered methods (duplicate chunk returning false, markParsed/markFailed on non-STAGED throwing):
        String ingId = UUID.randomUUID().toString();
        TestIngestRepository.Chunk chunk = new TestIngestRepository.Chunk(0, "a".repeat(32), "k1", 10, sha);
        ctx.tx(() -> {
            ingests.insert(new TestIngestRepository.Ingest(ingId, pid, msId, null, sha, 10,
                    TestIngestFormat.MANIFEST_NDJSON, "1", TestIngestState.STAGED, null, null,
                    Seed.ALICE.value(), T0, T0.plusSeconds(60)));
            assertThat(ingests.insertChunk(ingId, chunk, T0)).isTrue();
            return null;
        });
        assertThat(ctx.tx(() -> ingests.insertChunk(ingId, chunk, T0))).isFalse();
        ctx.tx(() -> {
            ingests.markParsed(ingId, "1", T0.plusSeconds(60));
            return null;
        });
        assertThatThrownBy(() -> ctx.tx(() -> {
            ingests.markParsed(ingId, "1", T0.plusSeconds(60));
            return null;
        })).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ctx.tx(() -> {
            ingests.markFailed(ingId, "1", T0.plusSeconds(60), 1L, "BAD");
            return null;
        })).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void projectAttrRepositoryCoversStaleUpdateInUseAndCountByMainCodeWithAllowedProjects() {
        Project p1 = seed.project();
        Project p2 = seed.project();
        ProjectAttrRepository repo = ctx.bean(ProjectAttrRepository.class);

        String attrName = "attr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        ProjectAttrDef def = ProjectAttrDef.of(attrName, "속성", "Attr", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                true, true, false, false, 5, null, null, 99, CodeState.ACTIVE, 0L, AuthorId.OWNER, T0);
        ctx.tx(() -> {
            repo.insertDefinition(def);
            return null;
        });
        assertThat(repo.inUse(attrName)).isFalse();
        assertThat(ctx.tx(() -> repo.updateDefinition(def, 99L))).isFalse();

        ctx.tx(() -> {
            repo.replace(p1.id().value(), attrName,
                    List.of(ProjectAttrValue.ofCode(attrName, CodeGroup.PROJECT_KIND, CodeValue.of("software"), true)),
                    AuthorId.OWNER, T0);
            return null;
        });
        assertThat(repo.inUse(attrName)).isTrue();

        // Empty allowedProjects returns {null: 0}.
        Map<String, Long> emptyCounts = repo.countByMainCode(attrName, List.of());
        assertThat(emptyCounts).hasSize(1);
        assertThat(emptyCounts.get(null)).isZero();

        // Non-empty allowedProjects counts both projects with a main code (p1) and without one (p2).
        Map<String, Long> scopedCounts = repo.countByMainCode(attrName, List.of(p1.id(), p2.id()));
        assertThat(scopedCounts.get("software")).isEqualTo(1L);
        assertThat(scopedCounts.get(null)).isEqualTo(1L);
    }
}
