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
import org.springframework.dao.DuplicateKeyException;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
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
    void testCaseRunScopeWaiverIngestAndMilestonePinRepositoriesCoverAllQueryAndGuardBranches() {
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

        TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        TestScopeRepository scopes = ctx.bean(TestScopeRepository.class);
        TestWaiverRepository waivers = ctx.bean(TestWaiverRepository.class);
        TestIngestRepository ingests = ctx.bean(TestIngestRepository.class);
        TestMilestonePin milestonePin = ctx.bean(TestMilestonePin.class);

        String c1 = code + "-TC-UNIT-0001";
        String c2 = code + "-TC-UNIT-0002";
        String c3 = code + "-TC-SEC-0001";
        String c4 = code + "-TC-MANUAL-0001";
        String sha = Sha256.ofText("manifest").hex();

        ctx.tx(() -> {
            String h1 = Sha256.ofText("pkg.A.t1()").hex();
            String h2 = Sha256.ofText("pkg.A.t2()").hex();
            String h3 = Sha256.ofText("pkg.A.t3()").hex();
            cases.insertCases(List.of(
                    new TestCaseRepository.Case(c1, pid, "UNIT", 1, 1, "T1", "Verify T1", null, null, null,
                            TestCasePriority.P1, "pkg.A.t1()", h1, h1, "junit5", "src/A.java", "smoke", null,
                            TestCaseState.ACTIVE, 0, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0),
                    new TestCaseRepository.Case(c2, pid, "UNIT", 2, 2, "T2", "Verify T2", null, null, null,
                            TestCasePriority.P2, "pkg.A.t2()", h2, h2, "junit5", "src/A.java", null, null,
                            TestCaseState.ACTIVE, 0, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0),
                    new TestCaseRepository.Case(c3, pid, "SEC", 1, 3, "T3", "Verify T3", null, null, null,
                            TestCasePriority.P1, "pkg.A.t3()", h3, h3, "pytest", "src/A.py", null, null,
                            TestCaseState.RETIRED, 0, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0),
                    new TestCaseRepository.Case(c4, pid, "MANUAL", 1, 4, "T4", "Manual check T4", "pre", "step",
                            "expected", TestCasePriority.P3, null, null, "manual:" + c4, null, null, null, null,
                            TestCaseState.ACTIVE, 0, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0)));
            TestRunRepository.Summary s0 = runs.ensureSummary(pid, msId);
            cases.linkCases(List.of(
                    new TestCaseRepository.MilestoneLink(pid, c1, msId, false, s0.publishSeq(), Seed.ALICE.value(), T0),
                    new TestCaseRepository.MilestoneLink(pid, c2, msId, false, s0.publishSeq(), Seed.ALICE.value(), T0),
                    new TestCaseRepository.MilestoneLink(pid, c3, msId, true, s0.publishSeq(), Seed.ALICE.value(), T0),
                    new TestCaseRepository.MilestoneLink(pid, c4, msId, false, s0.publishSeq(), Seed.ALICE.value(), T0)));
            cases.insertAliases(pid, List.of(new TestCaseRepository.Alias(c1, c4)), Seed.ALICE.value(), T0);
            return null;
        });

        // TestCaseRepository queries & branches:
        assertThat(cases.casePage(pid, msId, "SEC", TestCaseState.RETIRED, TestCasePriority.P1, "pytest", "pkg", 0, 10))
                .extracting(TestCaseRepository.Case::id)
                .containsExactly(c3);
        assertThat(cases.findCase(pid, c1)).isPresent();
        assertThat(cases.findCase(pid, code + "-TC-UNIT-9999")).isEmpty();
        assertThat(cases.milestoneLinksAmong(pid, msId, List.of(c1, c3))).containsKey(c3);
        assertThat(cases.aliasesOf(pid, List.of(c1))).containsEntry(c1, c4);
        assertThat(cases.aliasesByCase(pid, c4)).singleElement()
                .satisfies(a -> assertThat(a.oldCaseId()).isEqualTo(c1));
        assertThat(cases.caseMilestones(pid, c3)).singleElement().satisfies(cm -> assertThat(cm.disabled()).isTrue());
        assertThat(TestCaseRepository.ids(cases.casePage(pid, null, null, null, null, null, null, 0, 10)))
                .containsExactly(c1, c2, c3, c4);

        // Summary stale version guard & TestMilestonePin true/false:
        TestRunRepository.Summary currentSummary = runs.summary(pid, msId).orElseThrow();
        TestRunRepository.Summary staleSummary = new TestRunRepository.Summary(pid, msId, 0, 0, 0, 0, 0,
                currentSummary.publishSeq(), currentSummary.version() + 99);
        assertThatThrownBy(() -> ctx.tx(() -> runs.nextPublishSeq(staleSummary))).isInstanceOf(IllegalStateException.class);
        ctx.tx(() -> {
            milestonePin.pin(pid, msId);
            return null;
        });
        assertThatThrownBy(() -> ctx.tx(() -> {
            milestonePin.pin(pid, "no-such-ms");
            return null;
        })).isInstanceOfSatisfying(org.veridger.domain.error.LookupException.class,
                e -> assertThat(e.args()).containsExactly("milestone", "no-such-ms"));

        // TestRunRepository uncovered methods & branches + static SQL flakyInWindow:
        String runLocal = code + "-TR-0001";
        String runCi = code + "-TR-0002";
        String runFailed = code + "-TR-0003";
        String runOpen = code + "-TR-0004";
        ctx.tx(() -> {
            TestRunRepository.Run r1 = new TestRunRepository.Run(runLocal, pid, msId, 1, "rk-local", sha, "local",
                    TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                    Seed.ALICE.value(), T0, null, 0);
            runs.insertRun(r1);
            assertThat(runs.insertShard(runLocal, 1, sha, 2, Seed.ALICE.value(), T0)).isTrue();
            assertThat(runs.insertShard(runLocal, 1, sha, 2, Seed.ALICE.value(), T0)).isFalse();
            List<TestRunRepository.Result> r1Results = List.of(
                    new TestRunRepository.Result(c1, 1, TestOutcome.PASS, true, 2, null, null),
                    new TestRunRepository.Result(c2, 1, TestOutcome.FAIL, false, 1, 15L, "boom"));
            runs.insertResults(runLocal, r1Results);
            long seq1 = runs.nextPublishSeq(runs.summary(pid, msId).orElseThrow());
            runs.publish(r1, seq1, 1, 1, 0, 0, 1, T0.plusSeconds(10));
            runs.applyResults(pid, msId, r1, r1Results, seq1, T0.plusSeconds(10));

            TestRunRepository.Run r2 = new TestRunRepository.Run(runCi, pid, msId, 2, "rk-ci", sha, "ci",
                    TestRunSource.CI, "sub", "ref", "sha", 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                    "ci:1", T0.plusSeconds(20), null, 0);
            runs.insertRun(r2);
            List<TestRunRepository.Result> r2Results = List.of(
                    new TestRunRepository.Result(c1, 1, TestOutcome.PASS, true, 2, 12L, null));
            runs.insertResults(runCi, r2Results);
            long seq2 = runs.nextPublishSeq(runs.summary(pid, msId).orElseThrow());
            runs.publish(r2, seq2, 1, 0, 0, 0, 1, T0.plusSeconds(25));
            runs.applyResults(pid, msId, r2, r2Results, seq2, T0.plusSeconds(25));
            runs.applyResults(pid, msId, r1, r1Results, seq1, T0.plusSeconds(10));

            TestRunRepository.Run r3 = new TestRunRepository.Run(runFailed, pid, msId, 3, "rk-fail", sha, "env",
                    TestRunSource.LOCAL, null, null, null, 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0,
                    Seed.ALICE.value(), T0.plusSeconds(30), null, 0);
            runs.insertRun(r3);
            assertThat(runs.reopen(r3, sha, "env2")).isTrue();
            assertThat(runs.reopen(r3, sha, "env2")).isFalse();

            TestRunRepository.Run r4 = new TestRunRepository.Run(runOpen, pid, msId, 4, "rk-open", sha, "env",
                    TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                    Seed.ALICE.value(), T0.plusSeconds(40), null, 0);
            runs.insertRun(r4);
            runs.putSummary(new TestRunRepository.Summary(pid, msId, 3, 1, 1, 1, 0, seq2, 0));
            return null;
        });

        assertThat(runs.runs(pid, msId, 10)).hasSize(4);
        assertThat(runs.results(runLocal)).hasSize(2).anySatisfy(r -> {
            assertThat(r.flaky()).isTrue();
            assertThat(r.durationMs()).isNull();
        });
        assertThat(runs.tally(runLocal).flaky()).isEqualTo(1);
        assertThat(runs.unfinishedBefore(T0.plusSeconds(50), 10)).extracting(TestRunRepository.Run::id)
                .contains(runFailed, runOpen);
        assertThat(runs.countedStates(pid, msId)).containsKeys(c1, c2);
        assertThat(runs.countedStatesAmong(pid, msId, List.of(c1, c2))).containsKeys(c1, c2);
        assertThat(runs.flakyInWindow(pid, msId, List.of(c1), 5)).containsEntry(c1, 2);
        assertThat(runs.flakyInWindow(pid, msId, List.of(c1), 5, false)).containsEntry(c1, 1);
        assertThat(runs.summaries(pid)).containsKey(msId);
        assertThat(runs.caseResults(pid, msId, c1, 5)).hasSize(2);

        // unmetCandidatesPage returns c4 (MANUAL, NOT_RUN), c1 (flaky PASS), c2 (FAIL), skipping retired/disabled c3.
        List<TestCaseRepository.UnmetCandidate> unmet = cases.unmetCandidatesPage(pid, msId, "", 10);
        assertThat(unmet).extracting(TestCaseRepository.UnmetCandidate::caseId, TestCaseRepository.UnmetCandidate::outcome)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(c4, null),
                        org.assertj.core.groups.Tuple.tuple(c1, TestOutcome.PASS),
                        org.assertj.core.groups.Tuple.tuple(c2, TestOutcome.FAIL));

        // Guard exceptions on publish, move, reopen:
        TestRunRepository.Run loadedOpen = runs.run(runOpen).orElseThrow();
        TestRunRepository.Run staleOpen = new TestRunRepository.Run(runOpen, pid, msId, 4, "rk-open", sha, "env",
                TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                Seed.ALICE.value(), T0.plusSeconds(40), null, 99);
        assertThatThrownBy(() -> ctx.tx(() -> {
            runs.publish(staleOpen, 999L, 0, 0, 0, 0, 0, T0);
            return null;
        })).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> runs.move(loadedOpen, TestRunState.PUBLISHED, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ctx.tx(() -> runs.move(staleOpen, TestRunState.ABANDONED, 1))).isFalse();
        assertThatThrownBy(() -> runs.reopen(loadedOpen, sha, null))
                .isInstanceOf(IllegalArgumentException.class);

        // TestScopeRepository uncovered methods:
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner("ISSUE", code + "-I-0001");
        ctx.tx(() -> {
            scopes.replaceMembers(owner, pid, msId, List.of(c1, c2));
            return null;
        });
        assertThat(scopes.memberCount(owner)).isEqualTo(2);
        assertThat(scopes.memberPage(owner, "", 1)).containsExactly(c1);
        assertThat(scopes.memberPage(owner, c1, 5)).containsExactly(c2);
        assertThat(ctx.tx(() -> scopes.deleteSelector(owner, 999))).isFalse();
        ctx.tx(() -> {
            scopes.replaceMembers(owner, pid, msId, List.of());
            return null;
        });
        assertThat(scopes.memberCount(owner)).isZero();

        // TestWaiverRepository uncovered methods:
        String w1 = UUID.randomUUID().toString();
        String w2 = UUID.randomUUID().toString();
        ctx.tx(() -> {
            waivers.insert(new TestWaiverRepository.Waiver(w1, pid, msId, c1, TestWaiverKind.FLAKY, "r1",
                    TestWaiverState.REQUESTED, Seed.ALICE.value(), T0, null, null, null, 0));
            waivers.insert(new TestWaiverRepository.Waiver(w2, pid, msId, c2, TestWaiverKind.FLAKY, "r2",
                    TestWaiverState.REQUESTED, Seed.ALICE.value(), T0.plusSeconds(10), null, null, null, 0));
            return null;
        });
        assertThat(waivers.waiverPage(pid, msId, TestWaiverState.REQUESTED, T0.plusSeconds(10), w2, 10))
                .extracting(TestWaiverRepository.Waiver::id).containsExactly(w1);
        assertThat(ctx.tx(() -> waivers.decide(w1, 99L, TestWaiverState.APPROVED, Seed.BOB.value(), T0, "stale"))).isFalse();

        // TestIngestRepository (including nullable milestone_id for project-only MANIFEST_NDJSON):
        String ingId = UUID.randomUUID().toString();
        TestIngestRepository.Chunk chunk = new TestIngestRepository.Chunk(0, "a".repeat(32), "k1", 10, sha);
        ctx.tx(() -> {
            ingests.insert(new TestIngestRepository.Ingest(ingId, pid, null, null, sha, 10,
                    TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.STAGED, null, null,
                    Seed.ALICE.value(), T0, T0.plusSeconds(60)));
            assertThat(ingests.insertChunk(ingId, chunk, T0)).isTrue();
            return null;
        });
        assertThat(ingests.stagedManifest(pid, null, Seed.ALICE.value(), sha, 10)).isPresent();
        TestIngestRepository.Chunk duplicateNo = new TestIngestRepository.Chunk(0, "b".repeat(32), "k1", 10, sha);
        assertThat(ctx.tx(() -> {
            boolean inserted = ingests.insertChunk(ingId, duplicateNo, T0);
            assertThat(ingests.chunks(ingId)).hasSize(1);
            return inserted;
        })).isFalse();
        TestIngestRepository.Chunk duplicateKey = new TestIngestRepository.Chunk(1, "a".repeat(32), "k1", 10, sha);
        assertThatThrownBy(() -> ctx.tx(() -> ingests.insertChunk(ingId, duplicateKey, T0)))
                .isInstanceOf(DuplicateKeyException.class);
        ctx.tx(() -> {
            ingests.markParsed(ingId, "2", T0.plusSeconds(60));
            return null;
        });
        assertThatThrownBy(() -> ctx.tx(() -> {
            ingests.markParsed(ingId, "2", T0.plusSeconds(60));
            return null;
        })).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ctx.tx(() -> {
            ingests.markFailed(ingId, "2", T0.plusSeconds(60), 1L, "BAD");
            return null;
        })).isInstanceOf(IllegalStateException.class);

        // V56 ck_test_case_text CHECK rejects empty title and purpose on INSERT and UPDATE, and domain rejects blank strings
        var jdbc = ctx.bean(org.springframework.jdbc.core.simple.JdbcClient.class);
        assertThatThrownBy(() -> ctx.tx(() -> {
            jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, "
                    + "test_ref_key, state, version, created_by, created_at, updated_by, updated_at) "
                    + "VALUES (?, ?, 'UNIT', 99, 99, '', 'valid purpose', 'manual:chk1', 'ACTIVE', 0, ?, ?, ?, ?)")
                    .params(code + "-TC-UNIT-0099", pid, Seed.ALICE.value(), java.sql.Timestamp.from(T0),
                            Seed.ALICE.value(), java.sql.Timestamp.from(T0))
                    .update();
            return null;
        })).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> ctx.tx(() -> {
            jdbc.sql("UPDATE test_case SET purpose = '' WHERE project_id = ? AND id = ?")
                    .params(pid, c1).update();
            return null;
        })).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> org.veridger.domain.value.TestCaseText.requiredTitle("   ", "title"))
                .isInstanceOf(org.veridger.domain.error.ValidationException.class);
        assertThatThrownBy(() -> org.veridger.domain.value.TestCaseText.requiredPurpose("\t\u00A0\n", "purpose"))
                .isInstanceOf(org.veridger.domain.error.ValidationException.class);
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

        Map<String, Long> emptyCounts = repo.countByMainCode(attrName, List.of());
        assertThat(emptyCounts).hasSize(1);
        assertThat(emptyCounts.get(null)).isZero();

        Map<String, Long> scopedCounts = repo.countByMainCode(attrName, List.of(p1.id(), p2.id()));
        assertThat(scopedCounts.get("software")).isEqualTo(1L);
        assertThat(scopedCounts.get(null)).isEqualTo(1L);
    }

    @Test
    void bulkEnabledCasesNonCiStateTrackingAndLinkedSeqBoundariesWorkCleanly() {
        Project project = seed.project();
        String pid = project.id().value();
        String code = project.code().value();
        String msId = "ms-scale-" + UUID.randomUUID().toString().substring(0, 8);
        TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        TestWaiverRepository waivers = ctx.bean(TestWaiverRepository.class);
        String sha = Sha256.ofText("scale").hex();

        // 1. Insert 1,050 cases in a single unanalyzed tx -> exercises bulk non-join enabledCasesOfMilestone path
        int total = 1050;
        java.util.List<TestCaseRepository.Case> batchCases = new java.util.ArrayList<>(total);
        java.util.List<TestCaseRepository.MilestoneLink> batchLinks = new java.util.ArrayList<>(total);
        for (int i = 1; i <= total; i++) {
            String cid = String.format("%s-TC-UNIT-%04d", code, i);
            String ref = "scale::c" + i;
            String hash = Sha256.ofText(ref).hex();
            batchCases.add(new TestCaseRepository.Case(cid, pid, "UNIT", i, i, "Case " + i, "Purpose " + i,
                    null, null, null, null, ref, hash, hash, "junit", null, null, null,
                    TestCaseState.ACTIVE, 0L, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0));
            batchLinks.add(new TestCaseRepository.MilestoneLink(pid, cid, msId, i == total, 0L, Seed.ALICE.value(), T0));
        }
        ctx.tx(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, msId, "scale-1.0", "scale");
            cases.insertCases(batchCases);
            cases.linkCases(batchLinks);
            return null;
        });
        List<TestCaseRepository.Case> enabled = cases.enabledCasesOfMilestone(pid, msId);
        assertThat(enabled).hasSize(total - 1);
        assertThat(enabled.getFirst().id()).isEqualTo(code + "-TC-UNIT-0001");
        assertThat(enabled).extracting(TestCaseRepository.Case::id).isSorted().doesNotHaveDuplicates();

        // 2. Mixed LOCAL + CI runs: non-CI state stays isolated in test_case_state and respects publish_seq > linked_seq
        String c1 = code + "-TC-UNIT-0001";
        String c2 = code + "-TC-UNIT-0002";
        String c3 = code + "-TC-UNIT-0003";
        String rLocal1 = code + "-TR-0001";
        String rCi2 = code + "-TR-0002";
        TestRunRepository.Run localRun = new TestRunRepository.Run(rLocal1, pid, msId, 1, "local-1", sha, "linux",
                TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                Seed.ALICE.value(), T0, null, 0);
        TestRunRepository.Run ciRun = new TestRunRepository.Run(rCi2, pid, msId, 2, "ci-2", sha, "linux",
                TestRunSource.CI, "sub", "main", "abc", 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                Seed.ALICE.value(), T0.plusSeconds(10), null, 0);
        ctx.tx(() -> {
            runs.insertRun(localRun);
            runs.insertShard(rLocal1, 1, sha, 3, Seed.ALICE.value(), T0);
            runs.insertResults(rLocal1, List.of(
                    new TestRunRepository.Result(c1, 1, TestOutcome.PASS, false, 1, 5L, null),
                    new TestRunRepository.Result(c2, 1, TestOutcome.FAIL, false, 1, 5L, "bad"),
                    new TestRunRepository.Result(c3, 1, TestOutcome.PASS, false, 1, 5L, null)));
            runs.publish(localRun, 1L, 2, 1, 0, 0, 0, T0);
            runs.applyRun(pid, msId, localRun, 1L, T0);

            runs.insertRun(ciRun);
            runs.insertShard(rCi2, 1, sha, 2, Seed.ALICE.value(), T0.plusSeconds(10));
            runs.insertResults(rCi2, List.of(
                    new TestRunRepository.Result(c1, 1, TestOutcome.FAIL, false, 1, 5L, "ci fail"),
                    new TestRunRepository.Result(c3, 1, TestOutcome.PASS, false, 1, 5L, null)));
            runs.publish(ciRun, 2L, 1, 1, 0, 0, 0, T0.plusSeconds(10));
            runs.applyRun(pid, msId, ciRun, 2L, T0.plusSeconds(10));
            return null;
        });

        // CI-included sees seq=2 FAIL for c1; non-CI sees seq=1 PASS for c1 (O(|cases|) from test_case_state)
        assertThat(runs.countedStates(pid, msId, true).get(c1).outcome()).isEqualTo(TestOutcome.FAIL);
        assertThat(runs.countedStates(pid, msId, false).get(c1).outcome()).isEqualTo(TestOutcome.PASS);
        assertThat(runs.countedStatesAmong(pid, msId, List.of(c1, c2), false).get(c1).outcome())
                .isEqualTo(TestOutcome.PASS);
        assertThat(cases.unmetCandidatesPage(pid, msId, "", 10, true))
                .extracting(TestCaseRepository.UnmetCandidate::caseId).doesNotContain(c3);

        // Strict publish_seq > linked_seq boundary: when linked_seq == publish_seq (2), neither CI nor non-CI counts,
        // and PASS row c3 must reappear as NOT_RUN (outcome null) so mutating > to >= fails.
        ctx.tx(() -> {
            cases.updateMilestoneLink(pid, c1, msId, false, 2L, Seed.ALICE.value(), T0.plusSeconds(20));
            cases.updateMilestoneLink(pid, c3, msId, false, 2L, Seed.ALICE.value(), T0.plusSeconds(20));
            return null;
        });
        assertThat(runs.countedStates(pid, msId, true)).doesNotContainKey(c1);
        assertThat(runs.countedStates(pid, msId, false)).doesNotContainKey(c1);
        assertThat(cases.unmetCandidatesPage(pid, msId, "", 10, true))
                .extracting(TestCaseRepository.UnmetCandidate::caseId, TestCaseRepository.UnmetCandidate::outcome)
                .contains(
                        org.assertj.core.groups.Tuple.tuple(c1, null),
                        org.assertj.core.groups.Tuple.tuple(c2, TestOutcome.FAIL),
                        org.assertj.core.groups.Tuple.tuple(c3, null));
        ctx.tx(() -> {
            cases.updateMilestoneLink(pid, c3, msId, false, 1L, Seed.ALICE.value(), T0.plusSeconds(21));
            return null;
        });
        assertThat(cases.unmetCandidatesPage(pid, msId, "", 10, false))
                .extracting(TestCaseRepository.UnmetCandidate::caseId, TestCaseRepository.UnmetCandidate::outcome)
                .contains(org.assertj.core.groups.Tuple.tuple(c3, null));

        // APPROVED waiver excludes c2 from unmetCandidatesPage while REQUESTED keeps c1
        String wApproved = UUID.randomUUID().toString();
        String wRequested = UUID.randomUUID().toString();
        ctx.tx(() -> {
            waivers.insert(new TestWaiverRepository.Waiver(wApproved, pid, msId, c2, TestWaiverKind.FAIL, "approved",
                    TestWaiverState.REQUESTED, Seed.ALICE.value(), T0, null, null, null, 0));
            assertThat(waivers.decide(wApproved, 0L, TestWaiverState.APPROVED, Seed.BOB.value(), T0, "ok")).isTrue();
            waivers.insert(new TestWaiverRepository.Waiver(wRequested, pid, msId, c1, TestWaiverKind.NOT_RUN, "pending",
                    TestWaiverState.REQUESTED, Seed.ALICE.value(), T0, null, null, null, 0));
            return null;
        });
        List<String> unmetAfterWaiver = cases.unmetCandidatesPage(pid, msId, "", 10).stream()
                .map(TestCaseRepository.UnmetCandidate::caseId).toList();
        assertThat(unmetAfterWaiver).contains(c1).doesNotContain(c2);
    }
}
