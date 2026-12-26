// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.system.purpose.Session.operation;
import static org.veridger.system.purpose.Session.with;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;
import tools.jackson.databind.JsonNode;

/**
 * Work is approved by a session that had no part in it. The sessions of these tests may both work and review, so that a refusal
 * comes from what the session did and not from what it may do. Their project asks for no check, and a session gives one file as the
 * evidence of all that it does: what a completion needs is another purpose.
 */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.INDEPENDENT_REVIEW)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class IndependentReviewPurposeTest {

    private static final String APPROVED = "VERIFIED";
    private static final String SHOP = "review_shop";
    private static final String MILESTONE = "Spring";
    @AutoClose
    private final Ledger ledger;
    /** The sessions of these tests by the part that each has: a part in one record is none in another. */
    private final Map<String, Session> sessions = new HashMap<>();

    IndependentReviewPurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
    }

    @BeforeAll
    void addProject() {
        ledger.project(SHOP, Map.of());
        ledger.withoutChecks(SHOP);
        session("worker").batch(List.of(operation("milestone", Map.of("project_id", SHOP, "name", MILESTONE, "create", true)))).data();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0064")
    @ParameterizedTest
    @EnumSource
    @DisplayName("one session does the work and another approves it, with evidence of its own")
    void anotherSessionApproves(Unit unit) {
        Session worker = hooked("hooked worker", Ledger.WORK);
        Session reviewer = hooked("hooked reviewer", Ledger.REVIEW);
        String record = worker.creates(unit);
        reports(worker, unit, record);
        assertThat(reviewer.ask("ledger_review", reviewer.transition(unit, record, APPROVED)).refusal())
                .as("an approval without evidence").isEqualTo("EVIDENCE_REQUIRED");

        reviewer.reviews(unit, record, APPROVED, reviewer.evidence()).data();

        assertThat(worker.state(record)).isEqualTo(APPROVED);
        JsonNode approval = worker.history(record).valueStream().toList().getLast();
        assertThat(approval.path("author_id").asString()).isEqualTo(reviewer.author());
        assertThat(approval.path("to_state").asString()).isEqualTo(APPROVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0118")
    @ParameterizedTest
    @EnumSource
    @DisplayName("a reviewer neither approves nor overwrites work that changed after the reviewer read it")
    void whatNobodyReadIsNotApproved(Unit unit) {
        Session worker = session("worker");
        Session reviewer = session("reviewer");
        String record = worker.creates(unit);
        reports(worker, unit, record);
        long read = reviewer.version(record);
        Map<String, Object> approval = with(reviewer.transition(unit, record, APPROVED), Map.of("attachment_id", reviewer.evidence()));
        String title = "The total of every cart subtracts the discount";
        worker.edits(unit, record, Map.of("title", title));

        assertThat(reviewer.ask("ledger_review", approval).refusal()).isEqualTo("VERSION_CONFLICT");
        assertThat(reviewer.ask(unit.saveTool(), Map.of("id", record, "expected_version", read, "title", "Another title",
                "reason", Session.REASON)).refusal()).isEqualTo("VERSION_CONFLICT");
        assertThat(worker.state(record)).isEqualTo(unit.reported());
        assertThat(worker.reads(unit, record).path("title").asString()).isEqualTo(title);

        reviewer.reviews(unit, record, APPROVED, reviewer.evidence()).data();
        assertThat(worker.state(record)).isEqualTo(APPROVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0065")
    @ParameterizedTest
    @EnumSource
    @DisplayName("whoever had a part in the work neither approves it nor sends it back")
    void nobodyJudgesTheirOwnWork(Unit unit) {
        Map<String, Session> parts = new LinkedHashMap<>();
        for (String part : List.of("creator", "editor", "former owner", "owner", "deliverer", "reporter")) {
            parts.put(part, session(part));
        }
        Session editor = parts.get("editor");
        String record = parts.get("creator").creates(unit);
        editor.edits(unit, record, Map.of("title", "The total of the cart subtracts the discount"));
        editor.edits(unit, record, Map.of("owner_actor_id", parts.get("former owner").author()));
        editor.edits(unit, record, Map.of("owner_actor_id", parts.get("owner").author()));
        Session deliverer = parts.get("deliverer");
        deliverer.delivers(unit, record, Map.of("attachment_id", deliverer.evidence(), "mark_done", false)).data();
        reports(parts.get("reporter"), unit, record);
        if (unit == Unit.ISSUE) {
            // to report a problem is no part of its solution: whoever registered an issue may judge the solution
            parts.remove("creator");
        }

        Map<String, Object> approval = editor.transition(unit, record, APPROVED);
        parts.forEach((part, session) -> {
            Map<String, Object> judgement = with(approval, Map.of("attachment_id", session.evidence()));
            assertThat(session.ask("ledger_review", judgement).refusal()).as("the approval of the %s", part)
                    .isEqualTo("SAME_SESSION");
            assertThat(session.ask("ledger_review", with(judgement, Map.of("to", unit.working()))).refusal())
                    .as("the return of the %s", part).isEqualTo("SAME_SESSION");
        });
        assertThat(editor.state(record)).isEqualTo(unit.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0066")
    @Test
    @DisplayName("whoever only registered an issue may approve its solution")
    void theRegistrantOfAnIssueApproves() {
        Session registrant = session("registrant");
        Session worker = session("worker");
        String issue = registrant.creates(Unit.ISSUE);
        reports(worker, Unit.ISSUE, issue);

        registrant.reviews(Unit.ISSUE, issue, APPROVED, registrant.evidence()).data();

        assertThat(worker.state(issue)).isEqualTo(APPROVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0067")
    @ParameterizedTest
    @EnumSource
    @DisplayName("work on something else does not keep a session from approving")
    void otherWorkDoesNotMatter(Unit unit) {
        Session worker = session("worker");
        Session colleague = session("colleague");
        String record = worker.creates(unit);
        reports(worker, unit, record);
        String other = colleague.creates(unit);
        reports(colleague, unit, other);

        colleague.reviews(unit, record, APPROVED, colleague.evidence()).data();
        worker.reviews(unit, other, APPROVED, worker.evidence()).data();

        assertThat(worker.state(record)).isEqualTo(APPROVED);
        assertThat(worker.state(other)).isEqualTo(APPROVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0068")
    @ParameterizedTest
    @EnumSource
    @DisplayName("a reviewer who sent work back, or took that back, is still its reviewer")
    void aReturnIsNoPartInTheWork(Unit unit) {
        Session worker = session("worker");
        Session reviewer = session("reviewer");
        String record = worker.creates(unit);
        reports(worker, unit, record);

        reviewer.reviews(unit, record, unit.working(), reviewer.evidence()).data();
        reviewer.reviews(unit, record, unit.reported(), reviewer.evidence()).data();
        reviewer.reviews(unit, record, unit.working(), reviewer.evidence()).data();
        reports(worker, unit, record);
        reviewer.reviews(unit, record, APPROVED, reviewer.evidence()).data();

        assertThat(worker.state(record)).isEqualTo(APPROVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0069")
    @ParameterizedTest
    @EnumSource
    @DisplayName("a reviewer who does the work that was sent back is a worker, also when the tool of the reviewer reports it")
    void aReviewerWhoFinishesTheWorkIsAWorker(Unit unit) {
        Session worker = session("worker");
        Session reviewer = session("reviewer");
        String record = worker.creates(unit);
        reports(worker, unit, record);
        reviewer.reviews(unit, record, unit.working(), reviewer.evidence()).data();
        worker.delivers(unit, record, Map.of("attachment_id", worker.evidence(), "mark_done", false)).data();

        reviewer.reviews(unit, record, unit.reported(), reviewer.evidence()).data();

        assertThat(worker.state(record)).isEqualTo(unit.reported());
        assertThat(reviewer.reviews(unit, record, APPROVED, reviewer.evidence()).refusal()).isEqualTo("SAME_SESSION");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0070")
    @ParameterizedTest
    @EnumSource
    @DisplayName("a worker cannot approve after a return, however the work is reported again")
    void reportingAgainDoesNotMakeAReviewer(Unit unit) {
        Session worker = session("worker");
        Session reviewer = session("reviewer");
        String record = worker.creates(unit);
        reports(worker, unit, record);
        reviewer.reviews(unit, record, unit.working(), reviewer.evidence()).data();
        reports(worker, unit, record);

        assertThat(worker.reviews(unit, record, APPROVED, worker.evidence()).refusal()).isEqualTo("SAME_SESSION");
        assertThat(worker.state(record)).isEqualTo(unit.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0071")
    @ParameterizedTest
    @EnumSource
    @DisplayName("the tools of the worker approve nothing, one by one or in a batch")
    void theToolsOfTheWorkerApproveNothing(Unit unit) {
        Session worker = session("worker");
        String record = worker.creates(unit);
        reports(worker, unit, record);

        Map<String, Object> approval = worker.transition(unit, record, APPROVED);
        for (Session session : List.of(worker, session("reviewer"))) {
            Map<String, Object> attempt = with(approval, Map.of("attachment_id", session.evidence()));
            session.ask("ledger_transition", attempt).refusal();
            session.batch(List.of(operation("transition", attempt))).refusal();
        }

        assertThat(worker.state(record)).isEqualTo(unit.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0072")
    @ParameterizedTest
    @EnumSource
    @DisplayName("work that nobody reported as done cannot be approved")
    void unreportedWorkCannotBeApproved(Unit unit) {
        Session worker = session("worker");
        Session reviewer = session("reviewer");
        String record = worker.creates(unit);

        reviewer.reviews(unit, record, APPROVED, reviewer.evidence()).refusal();

        assertThat(worker.state(record)).isNotEqualTo(APPROVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0073")
    @Test
    @DisplayName("to merge an issue into another does not make its workers strangers to the other")
    void mergedWorkIsStillOnesOwn() {
        Session worker = session("worker");
        Session finisher = session("finisher");
        String merged = worker.creates(Unit.ISSUE);
        String target = finisher.creates(Unit.ISSUE);
        worker.delivers(Unit.ISSUE, merged, Map.of("attachment_id", worker.evidence(), "mark_done", false)).data();
        finisher.moves(Unit.ISSUE, merged, "MERGED", Map.of("merged_into", target)).data();
        reports(finisher, Unit.ISSUE, target);

        assertThat(worker.reviews(Unit.ISSUE, target, APPROVED, worker.evidence()).refusal()).isEqualTo("SAME_SESSION");
        assertThat(worker.state(target)).isEqualTo(Unit.ISSUE.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0074")
    @ParameterizedTest
    @EnumSource
    @DisplayName("whoever wrote a release criterion, chose what it is judged by or did that work does not decide on it")
    void nobodyDecidesOnTheirOwnCriterion(Unit unit) {
        Map<String, Session> parts = new LinkedHashMap<>();
        for (String part : List.of("writer", "editor", "one who linked", "one who unlinked", "deliverer", "worker")) {
            parts.put(part, session(part));
        }
        Session worker = parts.get("worker");
        String record = worker.creates(unit);
        Session deliverer = parts.get("deliverer");
        deliverer.delivers(unit, record, Map.of("attachment_id", deliverer.evidence(), "mark_done", false)).data();
        reports(worker, unit, record);
        String criterion = criterion(parts.get("writer"));
        parts.get("editor").does("ledger_criterion_save", Map.of("id", criterion, "expected_version", 1,
                "criterion_text", "Every total subtracts the discount", "reason", Session.REASON));
        links(parts.get("one who linked"), unit, criterion, record, false);
        Session colleague = session("colleague");
        String other = colleague.creates(unit);
        links(colleague, unit, criterion, other, false);
        links(parts.get("one who unlinked"), unit, criterion, other, true);

        long version = worker.version(criterion);
        parts.forEach((part, session) -> {
            for (String verdict : List.of("MET", "NOT_MET")) {
                assertThat(decides(session, criterion, version, verdict).refusal()).as("%s of the %s", verdict, part)
                        .isEqualTo("SAME_SESSION");
            }
        });
        assertThat(worker.state(criterion)).isEqualTo("UNKNOWN");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0075")
    @ParameterizedTest
    @ValueSource(strings = {"MET", "NOT_MET"})
    @DisplayName("a session without a part in a release criterion decides on it, also when it reviewed the work behind it")
    void aStrangerDecidesOnACriterion(String verdict) {
        Session worker = session("worker");
        Session reviewer = session("reviewer");
        String task = worker.creates(Unit.TASK);
        reports(worker, Unit.TASK, task);
        String criterion = criterion(worker);
        links(worker, Unit.TASK, criterion, task, false);
        reviewer.reviews(Unit.TASK, task, APPROVED, reviewer.evidence()).data();

        decides(reviewer, criterion, reviewer.version(criterion), verdict).data();

        assertThat(worker.state(criterion)).isEqualTo(verdict);
    }

    /** Reports the work on a record as done. */
    private static void reports(Session session, Unit unit, String record) {
        session.delivers(unit, record, Map.of("attachment_id", session.evidence())).data();
    }

    private static String criterion(Session writer) {
        String id = "criterion-" + UUID.randomUUID();
        writer.does("ledger_criterion_save", Map.of("id", id, "code", id, "project_id", SHOP, "milestone", MILESTONE,
                "criterion_text", "The total subtracts the discount", "reason", Session.REASON));
        return id;
    }

    private static void links(Session session, Unit unit, String criterion, String record, boolean remove) {
        session.does("ledger_link", Map.of("kind", "criterion_" + unit.token(), "a", criterion, "b", record, "remove", remove,
                "reason", Session.REASON));
    }

    private static Session.Answer decides(Session session, String criterion, long version, String verdict) {
        return session.ask("ledger_review", Map.of("entity", "criterion", "id", criterion, "expected_version", version,
                "to", verdict, "attachment_id", session.evidence(), "reason", Session.REASON));
    }

    /** A session that may do everything that these tests ask for, so that only what it did stands in its way. */
    private Session session(String part) {
        return sessions.computeIfAbsent(part, _ -> ledger.session(SHOP, Ledger.WORK_AND_REVIEW));
    }

    /** A session on the computer of the hook that may do only this. */
    private Session hooked(String part, List<String> scopes) {
        return sessions.computeIfAbsent(part, _ -> ledger.hooked(SHOP, scopes));
    }
}
