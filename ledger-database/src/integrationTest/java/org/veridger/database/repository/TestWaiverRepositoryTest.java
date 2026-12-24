// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestWaiverRepository.Waiver;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.support.TestCaseRows;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;

/** The waivers that excuse a test case of a milestone from its result: asked for, decided and expired. */
@VeridgerKind("INT")
@DatabaseTest
class TestWaiverRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.250000Z");

    private TestWaiverRepository waivers;
    private String project;
    private String code;
    private String milestone;
    private String later;
    private List<String> cases;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        waivers = context.bean(TestWaiverRepository.class);
        Project created = new Seed(context).project();
        TestCaseRows rows = new TestCaseRows(context.bean(JdbcClient.class), created, T0);
        project = created.id().value();
        code = created.code().value();
        milestone = rows.milestone("1.0", 1);
        later = rows.milestone("2.0", 2);
        cases = rows.cases(3);
    }

    /** A waiver id of this test's project: the ids are unique over every project. */
    private String w(String name) {
        return code + "-" + name;
    }

    private Waiver ask(String id, String milestoneId, String caseId, Instant at) {
        Waiver waiver = new Waiver(id, project, milestoneId, caseId, TestWaiverKind.FLAKY, "flaky on CI", TestWaiverState.REQUESTED,
                "claude:alice", at, null, null, null, 0);
        waivers.insert(waiver);
        return waiver;
    }

    private void decide(String id, TestWaiverState to) {
        assertThat(waivers.decide(id, waivers.find(id).orElseThrow().version(), new TestWaiverRepository.Decision(to,
                "user:owner", T0.plusSeconds(600), "decided")))
                .isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7481")
    @Test
    @DisplayName("an asked waiver reads back whole as requested at version 0; a decision moves it once per version and records who, "
            + "when and why")
    void aWaiverIsAskedAndDecided() {
        Waiver asked = ask(w("w-1"), milestone, cases.getFirst(), T0);

        assertThat(waivers.find(w("w-1"))).contains(asked);
        assertThat(waivers.decide(w("w-1"), 0, new TestWaiverRepository.Decision(TestWaiverState.APPROVED, "user:owner",
                T0.plusSeconds(60), "known flake"))).isTrue();
        assertThat(waivers.decide(w("w-1"), 0, new TestWaiverRepository.Decision(TestWaiverState.REJECTED, "user:owner",
                T0.plusSeconds(61), "late"))).isFalse();
        assertThat(waivers.find(w("w-1"))).contains(new Waiver(w("w-1"), project, milestone, cases.getFirst(), TestWaiverKind.FLAKY, "flaky on CI",
                TestWaiverState.APPROVED, "claude:alice", T0, "user:owner", T0.plusSeconds(60), "known flake", 1));
        assertThat(waivers.find(w("w-2"))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7482")
    @Test
    @DisplayName("the waivers of a milestone in the states asked for are listed by case, then by request")
    void theWaiversOfAMilestone() {
        ask(w("w-b"), milestone, cases.get(1), T0);
        ask(w("w-a2"), milestone, cases.get(0), T0.plusSeconds(5));
        ask(w("w-a1"), milestone, cases.get(0), T0);
        ask(w("w-later"), later, cases.getFirst(), T0);
        decide(w("w-a1"), TestWaiverState.REJECTED);

        assertThat(waivers.ofMilestone(project, milestone, List.of(TestWaiverState.REQUESTED, TestWaiverState.REJECTED)))
                .extracting(Waiver::id).containsExactly(w("w-a1"), w("w-a2"), w("w-b"));
        assertThat(waivers.ofMilestone(project, milestone, List.of(TestWaiverState.REQUESTED))).extracting(Waiver::id)
                .containsExactly(w("w-a2"), w("w-b"));
        assertThat(waivers.ofMilestone(project, later, List.of(TestWaiverState.APPROVED))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10048")
    @Test
    @DisplayName("the standing waiver of a case in one milestone moves to another case; a decided one and that of another milestone stay")
    void aStandingWaiverMoves() {
        ask(w("w-old"), milestone, cases.getFirst(), T0);
        decide(w("w-old"), TestWaiverState.REJECTED);
        ask(w("w-now"), milestone, cases.getFirst(), T0.plusSeconds(5));
        ask(w("w-later"), later, cases.getFirst(), T0);

        waivers.moveStanding(project, milestone, cases.getFirst(), cases.get(2));

        assertThat(waivers.standing(project, milestone, cases.get(2))).hasValueSatisfying(moved -> {
            assertThat(moved.id()).isEqualTo(w("w-now"));
            assertThat(moved.version()).isEqualTo(1);
        });
        assertThat(waivers.ofCase(project, cases.getFirst(), 10)).extracting(Waiver::id)
                .containsExactlyInAnyOrder(w("w-old"), w("w-later"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7483")
    @Test
    @DisplayName("a page of waivers is the newest requested first, a tie by id descending, filtered by milestone and state, and goes "
            + "on after a (time, id) key")
    void waiversArePaged() {
        ask(w("w-1"), milestone, cases.get(0), T0);
        ask(w("w-2"), milestone, cases.get(1), T0.plusSeconds(10));
        ask(w("w-3"), milestone, cases.get(2), T0.plusSeconds(10));
        ask(w("w-4"), later, cases.get(0), T0.plusSeconds(20));
        decide(w("w-1"), TestWaiverState.APPROVED);

        assertThat(waivers.waiverPage(project, null, null, null, null, 10)).extracting(Waiver::id)
                .containsExactly(w("w-4"), w("w-3"), w("w-2"), w("w-1"));
        assertThat(waivers.waiverPage(project, null, null, null, null, 2)).extracting(Waiver::id).containsExactly(w("w-4"), w("w-3"));
        assertThat(waivers.waiverPage(project, null, null, T0.plusSeconds(10), w("w-3"), 10)).extracting(Waiver::id)
                .containsExactly(w("w-2"), w("w-1"));
        assertThat(waivers.waiverPage(project, null, null, T0.plusSeconds(10), null, 10)).as("half a key is no key")
                .hasSize(4);
        assertThat(waivers.waiverPage(project, milestone, null, null, null, 10)).extracting(Waiver::id)
                .containsExactly(w("w-3"), w("w-2"), w("w-1"));
        assertThat(waivers.waiverPage(project, milestone, TestWaiverState.REQUESTED, null, null, 10)).extracting(Waiver::id)
                .containsExactly(w("w-3"), w("w-2"));
        assertThat(waivers.waiverPage(project, null, TestWaiverState.APPROVED, null, null, 10)).extracting(Waiver::id)
                .containsExactly(w("w-1"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7484")
    @Test
    @DisplayName("the waivers of a case are the newest first, at most as many as asked for; the approved cases among some are those "
            + "with an approved waiver on the milestone")
    void theWaiversOfACase() {
        ask(w("w-1"), milestone, cases.get(0), T0);
        ask(w("w-2"), later, cases.get(0), T0.plusSeconds(5));
        ask(w("w-3"), milestone, cases.get(1), T0);
        decide(w("w-1"), TestWaiverState.APPROVED);
        decide(w("w-2"), TestWaiverState.APPROVED);

        assertThat(waivers.ofCase(project, cases.getFirst(), 10)).extracting(Waiver::id).containsExactly(w("w-2"), w("w-1"));
        assertThat(waivers.ofCase(project, cases.getFirst(), 1)).extracting(Waiver::id).containsExactly(w("w-2"));
        assertThat(waivers.approvedCasesAmong(project, milestone, cases)).containsExactly(cases.getFirst());
        assertThat(waivers.approvedCasesAmong(project, milestone, List.of())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7485")
    @Test
    @DisplayName("the standing waiver of a case is the asked or approved one; expiring ends the standing waivers of the case in one "
            + "milestone, or in every milestone of the project")
    void standingWaiversExpire() {
        ask(w("w-1"), milestone, cases.get(0), T0);
        ask(w("w-2"), later, cases.get(0), T0);
        ask(w("w-3"), milestone, cases.get(1), T0);
        ask(w("w-old"), milestone, cases.get(0), T0.minusSeconds(60));
        decide(w("w-old"), TestWaiverState.WITHDRAWN);
        decide(w("w-2"), TestWaiverState.APPROVED);

        assertThat(waivers.standing(project, milestone, cases.get(0))).map(Waiver::id).contains(w("w-1"));
        assertThat(waivers.standing(project, later, cases.get(0))).map(Waiver::id).contains(w("w-2"));
        assertThat(waivers.standing(project, later, cases.get(1))).isEmpty();

        assertThat(waivers.expireStandingOfCase(project, milestone, cases.get(0), "system", T0.plusSeconds(900), "case changed"))
                .isEqualTo(1);
        assertThat(waivers.standing(project, milestone, cases.get(0))).isEmpty();
        assertThat(waivers.find(w("w-1")).orElseThrow()).extracting(Waiver::state, Waiver::decidedBy, Waiver::decidedAt, Waiver::version)
                .containsExactly(TestWaiverState.EXPIRED, "system", T0.plusSeconds(900), 1L);
        assertThat(waivers.find(w("w-old")).orElseThrow().state()).isEqualTo(TestWaiverState.WITHDRAWN);

        assertThat(waivers.expireStandingOfCaseInProject(project, cases.getFirst(), "system", T0.plusSeconds(901), "case retired"))
                .isEqualTo(1);
        assertThat(waivers.find(w("w-2")).orElseThrow().state()).isEqualTo(TestWaiverState.EXPIRED);
        assertThat(waivers.find(w("w-3")).orElseThrow().state()).isEqualTo(TestWaiverState.REQUESTED);
        assertThat(waivers.expireStandingOfCaseInProject(project, cases.getFirst(), "system", T0.plusSeconds(902), "again")).isZero();
    }
}
