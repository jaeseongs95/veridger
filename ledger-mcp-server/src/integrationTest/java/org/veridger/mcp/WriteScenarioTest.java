// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.write.WriteStatus;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.BatchResults;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Calls.Fields;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs.CaseRecorded;
import org.veridger.mcp.tool.WriteOutputs.Corrected;
import org.veridger.mcp.tool.WriteOutputs.DeliverableRecorded;
import org.veridger.mcp.tool.WriteOutputs.Linked;
import org.veridger.mcp.tool.WriteOutputs.Saved;
import org.veridger.mcp.tool.WriteOutputs.Transitioned;

/**
 * MCW-025: end-to-end 2.0 universal ledger lifecycle through the MCP tools: an issue is created, replayed, edited,
 * given a deliverable (moving to RESOLVED), and independently verified; a specification is created, completed with a
 * deliverable, and independently verified; a task moves through ACTIVE, REPORTED_DONE, and VERIFIED; links, batch writes,
 * observed cases, and history corrections are exercised. Each step works in a project of its own and first writes what the step
 * starts from, so that it needs no other step.
 */
@VeridgerKind("INT")
@McpServerTest
class WriteScenarioTest {

    private static final String AUTHOR_LOGIN = "ledger_author";
    private static final String REVIEWER_LOGIN = "ledger_reviewer";

    private static Saved savedByTheAuthor(String entity, String id, long version) {
        return new Saved(WriteStatus.COMMITTED, entity, id, version, 0, Scenario.AUTHOR, AUTHOR_LOGIN, null);
    }

    private static Saved createIssue(McpSession session, Scenario scenario, String operationKey) {
        return session.ok("ledger_issue_save",
                Calls.IssueSave.create(scenario.projectId(), "first issue", Scenario.AUTHOR).withOperationKey(operationKey),
                Saved.class);
    }

    private static Saved createIssue(McpSession session, Scenario scenario) {
        return createIssue(session, scenario, UUID.randomUUID().toString());
    }

    /** The first issue of the project, edited once: it is at version 2. */
    private static Saved editedIssue(McpSession session, Scenario scenario) {
        createIssue(session, scenario);
        return session.ok("ledger_issue_save",
                Calls.IssueSave.editTitle(scenario.issueId(1), 1, "edited", Scenario.AUTHOR), Saved.class);
    }

    private static DeliverableRecorded recordDeliverable(McpSession session, Scenario scenario) {
        return session.ok("ledger_record_deliverable",
                Ledger.withAttachment(session,
                        Calls.RecordDeliverable.ofIssue(scenario.issueId(1), "rev-doc-01", Scenario.AUTHOR),
                        Ledger.uploadEvidence(session, Scenario.AUTHOR)).with("expected_version", 2),
                DeliverableRecorded.class);
    }

    /** The first issue of the project at RESOLVED, version 3. */
    private static DeliverableRecorded resolvedIssue(McpSession session, Scenario scenario) {
        editedIssue(session, scenario);
        return recordDeliverable(session, scenario);
    }

    private static Transitioned verifyIssue(McpSession session, Scenario scenario) {
        return session.ok("ledger_review",
                Ledger.withAttachment(session, Calls.Review.of("issue", scenario.issueId(1), 3, "VERIFIED", Scenario.REVIEWER),
                        Ledger.uploadEvidence(session, Scenario.REVIEWER)),
                Transitioned.class);
    }

    private static Saved createSpec(McpSession session, Scenario scenario) {
        return session.ok("ledger_spec_save",
                Calls.SpecSave.create(scenario.projectId(), "scene 03 lighting spec", Scenario.AUTHOR), Saved.class);
    }

    private static DeliverableRecorded completeSpec(McpSession session, Scenario scenario) {
        return session.ok("ledger_record_deliverable",
                Ledger.withAttachment(session,
                        Calls.RecordDeliverable.ofSpec(scenario.specId(1), "cut-s03-v2", Scenario.AUTHOR),
                        Ledger.uploadEvidence(session, Scenario.AUTHOR)),
                DeliverableRecorded.class);
    }

    private static Transitioned verifySpec(McpSession session, Scenario scenario) {
        return session.ok("ledger_review",
                Ledger.withAttachment(session, Calls.Review.of("spec", scenario.specId(1), 2, "VERIFIED", Scenario.REVIEWER),
                        Ledger.uploadEvidence(session, Scenario.REVIEWER)),
                Transitioned.class);
    }

    private static Saved createTask(McpSession session, Scenario scenario) {
        return session.ok("ledger_task_save",
                Calls.TaskSave.create(scenario.projectId(), "first task", Scenario.AUTHOR), Saved.class);
    }

    /** Takes the first task of the project from PLANNED to VERIFIED; answers the three transitions. */
    private static List<Transitioned> verifyTask(McpSession session, Scenario scenario) {
        String task = scenario.taskId(1);
        Transitioned active = session.ok("ledger_transition",
                Calls.Transition.of("task", task, 1, "ACTIVE", Scenario.AUTHOR), Transitioned.class);
        Transitioned done = session.ok("ledger_transition",
                Ledger.withAttachment(session, Calls.Transition.of("task", task, 2, "COMPLETED", Scenario.AUTHOR)
                        .withEvidence(Scenario.EVIDENCE), Ledger.uploadEvidence(session, Scenario.AUTHOR)),
                Transitioned.class);
        Transitioned verified = session.ok("ledger_review",
                Ledger.withAttachment(session, Calls.Review.of("task", task, 3, "VERIFIED", Scenario.REVIEWER),
                        Ledger.uploadEvidence(session, Scenario.REVIEWER)),
                Transitioned.class);
        return List.of(active, done, verified);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0832")
    @Test
    @DisplayName("MCW-025 step 01: the author creates an issue and gets the next <CODE>-I-NNNN id")
    void theFirstIssueGetsTheNextId(McpSession session, Scenario scenario) {
        Saved result = createIssue(session, scenario, UUID.randomUUID().toString());

        assertThat(result).usingRecursiveComparison().ignoringFields("historyId")
                .isEqualTo(savedByTheAuthor("issue", scenario.issueId(1), 1));
        assertThat(result.historyId()).isPositive();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0833")
    @Test
    @DisplayName("MCW-025 step 02: the same operation key again is a replay of the same result")
    void replayTheCreation(McpSession session, Scenario scenario) {
        String operationKey = UUID.randomUUID().toString();
        Saved created = createIssue(session, scenario, operationKey);
        Saved replay = createIssue(session, scenario, operationKey);

        assertThat(replay.historyId()).isEqualTo(created.historyId());
        assertThat(replay).usingRecursiveComparison().ignoringFields("historyId")
                .isEqualTo(savedByTheAuthor("issue", scenario.issueId(1), 1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0834")
    @Test
    @DisplayName("MCW-025 step 03: a stale version is refused, the current version edits")
    void editWithTheCurrentVersion(McpSession session, Scenario scenario) {
        Saved created = createIssue(session, scenario);
        String issue = scenario.issueId(1);

        ToolError stale = session.failed("ledger_issue_save",
                Calls.IssueSave.editTitle(issue, 7, "edited", Scenario.AUTHOR));
        Saved edited = session.ok("ledger_issue_save",
                Calls.IssueSave.editTitle(issue, 1, "edited", Scenario.AUTHOR), Saved.class);

        assertThat(stale.code()).isEqualTo("VERSION_CONFLICT");
        assertThat(edited).usingRecursiveComparison().ignoringFields("historyId")
                .isEqualTo(savedByTheAuthor("issue", issue, 2));
        assertThat(edited.historyId()).isGreaterThan(created.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0835")
    @Test
    @DisplayName("MCW-025 step 04: RESOLVED needs a deliverable; recording the deliverable moves the issue to RESOLVED")
    void recordTheDeliverable(McpSession session, Scenario scenario) {
        Saved edited = editedIssue(session, scenario);
        String issue = scenario.issueId(1);

        ToolError withoutDeliverable = session.failed("ledger_transition",
                Calls.Transition.of("issue", issue, 2, "RESOLVED", Scenario.AUTHOR));
        DeliverableRecorded deliverable = recordDeliverable(session, scenario);

        assertThat(withoutDeliverable.code()).isEqualTo("DELIVERABLE_REQUIRED");
        assertThat(deliverable).usingRecursiveComparison().ignoringFields("historyId", "deliverableId", "transitionHistoryId")
                .isEqualTo(new DeliverableRecorded(WriteStatus.COMMITTED, "issue", issue, 0, "RESOLVED",
                        Scenario.AUTHOR, 3, 0, 0L, Scenario.AUTHOR, AUTHOR_LOGIN, null));
        assertThat(deliverable.historyId()).isGreaterThan(edited.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0836")
    @Test
    @DisplayName("MCW-025 step 05: the author session cannot self-verify, and a session without any grant is not told that the issue exists")
    void theAuthorAndTheUngrantedCannotVerify(McpSession session, Scenario scenario) {
        resolvedIssue(session, scenario);
        String issue = scenario.issueId(1);

        ToolError author = session.failed("ledger_review",
                Calls.Review.of("issue", issue, 3, "VERIFIED", Scenario.AUTHOR));
        ToolError ungranted = session.failed("ledger_review",
                Calls.Review.of("issue", issue, 3, "VERIFIED", Scenario.NOGRANT));

        assertThat(author.code()).isEqualTo("SAME_SESSION");
        assertThat(ungranted.code()).isEqualTo("NOT_FOUND");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0837")
    @Test
    @DisplayName("MCW-025 step 06: the reviewer verifies the issue through ledger_review")
    void theReviewerVerifiesTheIssue(McpSession session, Scenario scenario) {
        DeliverableRecorded deliverable = resolvedIssue(session, scenario);

        Transitioned verified = verifyIssue(session, scenario);

        assertThat(verified).usingRecursiveComparison().ignoringFields("historyId")
                .isEqualTo(new Transitioned(WriteStatus.COMMITTED, "issue", scenario.issueId(1), "RESOLVED", "VERIFIED", 4, 0,
                        Scenario.REVIEWER, REVIEWER_LOGIN, null));
        assertThat(verified.historyId()).isGreaterThan(deliverable.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0838")
    @Test
    @DisplayName("MCW-025 step 07: a specification is created, completed with a deliverable, refused self-review, and verified by an independent reviewer")
    void theSpecRunsThroughCompletionAndReview(McpSession session, Scenario scenario) {
        String spec = scenario.specId(1);
        Saved created = createSpec(session, scenario);
        ToolError withoutEvidence = session.failed("ledger_transition",
                Calls.Transition.of("spec", spec, 1, "COMPLETED", Scenario.AUTHOR));
        DeliverableRecorded completed = completeSpec(session, scenario);
        ToolError selfReview = session.failed("ledger_review",
                Calls.Review.of("spec", spec, 2, "VERIFIED", Scenario.AUTHOR));
        Transitioned verified = verifySpec(session, scenario);

        assertThat(created).usingRecursiveComparison().ignoringFields("historyId")
                .isEqualTo(savedByTheAuthor("spec", spec, 1));
        assertThat(withoutEvidence.code()).isEqualTo("EVIDENCE_REQUIRED");
        assertThat(completed.targetState()).isEqualTo("COMPLETED");
        assertThat(selfReview.code()).isEqualTo("SAME_SESSION");
        assertThat(verified).usingRecursiveComparison().ignoringFields("historyId")
                .isEqualTo(new Transitioned(WriteStatus.COMMITTED, "spec", spec, "COMPLETED", "VERIFIED", 3, 0,
                        Scenario.REVIEWER, REVIEWER_LOGIN, null));
        assertThat(verified.historyId()).isGreaterThan(created.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0839")
    @Test
    @DisplayName("MCW-025 step 08: a task is created, moved to ACTIVE and COMPLETED, and verified by the reviewer")
    void theTaskRunsThroughItsStates(McpSession session, Scenario scenario) {
        String task = scenario.taskId(1);
        Saved created = createTask(session, scenario);

        List<Transitioned> transitions = verifyTask(session, scenario);

        assertThat(created).usingRecursiveComparison().ignoringFields("historyId")
                .isEqualTo(savedByTheAuthor("task", task, 1));
        assertThat(transitions).usingRecursiveFieldByFieldElementComparatorIgnoringFields(
                "historyId").containsExactly(
                        new Transitioned(WriteStatus.COMMITTED, "task", task, "PLANNED", "ACTIVE", 2, 0,
                                Scenario.AUTHOR, AUTHOR_LOGIN, null),
                        new Transitioned(WriteStatus.COMMITTED, "task", task, "ACTIVE", "COMPLETED", 3, 0,
                                Scenario.AUTHOR, AUTHOR_LOGIN, null),
                        new Transitioned(WriteStatus.COMMITTED, "task", task, "COMPLETED", "VERIFIED", 4, 0,
                                Scenario.REVIEWER, REVIEWER_LOGIN, null));
        assertThat(transitions.getLast().historyId()).isGreaterThan(created.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0841")
    @Test
    @DisplayName("MCW-025 step 10: the issue, spec, and task are linked, and a duplicate link is refused")
    void entitiesAreLinked(McpSession session, Scenario scenario) {
        createIssue(session, scenario);
        createSpec(session, scenario);
        Saved createdTask = createTask(session, scenario);
        String issue = scenario.issueId(1);
        String spec = scenario.specId(1);
        String task = scenario.taskId(1);

        Linked issueTask = session.ok("ledger_link", Calls.Link.of("issue_task", issue, task, Scenario.AUTHOR),
                Linked.class);
        Linked specTask = session.ok("ledger_link", Calls.Link.of("spec_task", spec, task, Scenario.AUTHOR),
                Linked.class);
        ToolError again = session.failed("ledger_link", Calls.Link.of("issue_task", issue, task, Scenario.AUTHOR));

        assertThat(issueTask).usingRecursiveComparison().ignoringFields("historyId")
                .isEqualTo(new Linked(WriteStatus.COMMITTED, "issue_task", issue + "|" + task, false, 0,
                        Scenario.AUTHOR, AUTHOR_LOGIN, null));
        assertThat(specTask.entity()).isEqualTo("spec_task");
        assertThat(again.code()).isEqualTo("NOTHING_CHANGES");
        assertThat(specTask.historyId()).isGreaterThan(createdTask.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0842")
    @Test
    @DisplayName("MCW-025 step 11: a batch saves an issue and links it to the task in one transaction")
    void aBatchWritesTwoRows(McpSession session, Scenario scenario) {
        Saved createdTask = createTask(session, scenario);
        String task = scenario.taskId(1);
        String issue = scenario.issueId(1);

        BatchResults batch = session.ok("ledger_batch", Calls.Batch.of(Scenario.AUTHOR,
                Calls.Op.save("issue", Fields.issue(scenario.projectId(), "second issue")),
                Calls.Op.link("issue_task", issue, task)), BatchResults.class);

        assertThat(batch.status()).isEqualTo(WriteStatus.COMMITTED);
        assertThat(batch.count()).isEqualTo(2);
        assertThat(batch.author()).isEqualTo(Scenario.AUTHOR);
        assertThat(batch.login()).isEqualTo(AUTHOR_LOGIN);
        assertThat(batch.results()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("historyId")
                .containsExactly(
                        new BatchResults.Entry(null, "issue", issue, 1L, 0L,
                                null, null, null, null, null, null, null, null, null, null, null,
                                null, null, null),
                        new BatchResults.Entry(null, "issue_task", issue + "|" + task, null, 0L,
                                null, null, null, null, null, null, null, null, null, null, null,
                                null, false, null));
        assertThat(Objects.requireNonNull(batch.results().getLast().historyId())).isGreaterThan(createdTask.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0843")
    @Test
    @DisplayName("MCW-025 step 12: an observed case is recorded under the issue")
    void aCaseIsRecorded(McpSession session, Scenario scenario) {
        Saved created = createIssue(session, scenario);
        String issue = scenario.issueId(1);

        CaseRecorded recorded = session.ok("ledger_record_case",
                Calls.RecordCase.of(issue, "seen once more", Scenario.AUTHOR), CaseRecorded.class);

        assertThat(recorded).usingRecursiveComparison().ignoringFields("historyId", "caseId")
                .isEqualTo(new CaseRecorded(WriteStatus.COMMITTED, "issue_case", issue + "|" + recorded.caseId(),
                        0, issue, 0, Scenario.AUTHOR, AUTHOR_LOGIN, null));
        assertThat(recorded.historyId()).isGreaterThan(created.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0844")
    @Test
    @DisplayName("MCW-025 step 13: a history row is marked wrong with a CORRECT row")
    void aHistoryRowIsCorrected(McpSession session, Scenario scenario) {
        Saved created = createIssue(session, scenario);

        Corrected corrected = session.ok("ledger_correct", Calls.Correct.of(created.historyId(), Scenario.AUTHOR),
                Corrected.class);

        assertThat(corrected).usingRecursiveComparison().ignoringFields("historyId")
                .isEqualTo(new Corrected(WriteStatus.COMMITTED, created.historyId(), 0, Scenario.AUTHOR,
                        AUTHOR_LOGIN, null));
        assertThat(corrected.historyId()).isGreaterThan(created.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0845")
    @Test
    @DisplayName("MCW-025 step 14: the reader sees the verified issue, verified spec, verified task, and history")
    void theReaderSeesTheResult(McpSession session, Scenario scenario) {
        resolvedIssue(session, scenario);
        verifyIssue(session, scenario);
        createSpec(session, scenario);
        completeSpec(session, scenario);
        verifySpec(session, scenario);
        createTask(session, scenario);
        verifyTask(session, scenario);
        String issue = scenario.issueId(1);
        String spec = scenario.specId(1);
        String task = scenario.taskId(1);

        ReadOutputs.Issue readIssue = session.ok("ledger_issue", new Calls.IdOnly(issue), ReadOutputs.Issue.class);
        ReadOutputs.Spec readSpec = session.ok("ledger_spec", new Calls.IdOnly(spec), ReadOutputs.Spec.class);
        ReadOutputs.Got got = Ledger.get(session, issue, spec, task);

        assertThat(readIssue.id()).isEqualTo(issue);
        assertThat(readIssue.status()).isEqualTo("VERIFIED");
        assertThat(readIssue.version()).isEqualTo(4);
        assertThat(readIssue.createdBy()).isEqualTo(Scenario.AUTHOR);
        assertThat(readIssue.resolvedBy()).isEqualTo(Scenario.AUTHOR);
        assertThat(readIssue.title()).isEqualTo("edited");
        assertThat(readSpec.id()).isEqualTo(spec);
        assertThat(readSpec.status()).isEqualTo("VERIFIED");
        assertThat(readSpec.version()).isEqualTo(3);
        assertThat(readSpec.completedBy()).isEqualTo(Scenario.AUTHOR);
        assertThat(got.items()).extracting(ReadOutputs.GotItem::state)
                .containsExactlyInAnyOrder("VERIFIED", "VERIFIED", "VERIFIED");
        assertThat(Ledger.history(session, scenario.projectId())).extracting(ReadOutputs.History::authorId)
                .doesNotContain(Scenario.NOGRANT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0846")
    @Test
    void mcpSeparatelyEnforcesIssueAndSpecificationCreationAndEditing(McpSession session, Scenario scenario) {
        String creator = scenario.actorWith("creator", "issue_create", "spec_create");
        String editor = scenario.actorWith("editor", "issue_update", "spec_update");
        Saved createdIssue = session.ok("ledger_issue_save",
                Calls.IssueSave.create(scenario.projectId(), "new issue", creator), Saved.class);
        Saved createdSpec = session.ok("ledger_spec_save",
                Calls.SpecSave.create(scenario.projectId(), "new spec", creator), Saved.class);

        assertThat(session.failed("ledger_issue_save",
                Calls.IssueSave.editTitle(createdIssue.id(), 1, "blocked issue edit", creator)).code())
                .isEqualTo("SESSION_NOT_GRANTED");
        assertThat(session.failed("ledger_spec_save",
                Calls.SpecSave.editTitle(createdSpec.id(), 1, "blocked spec edit", creator)).code())
                .isEqualTo("SESSION_NOT_GRANTED");
        assertThat(session.failed("ledger_issue_save",
                Calls.IssueSave.create(scenario.projectId(), "blocked issue creation", editor)).code())
                .isEqualTo("SESSION_NOT_GRANTED");
        assertThat(session.failed("ledger_spec_save",
                Calls.SpecSave.create(scenario.projectId(), "blocked spec creation", editor)).code())
                .isEqualTo("SESSION_NOT_GRANTED");

        assertThat(session.ok("ledger_issue_save",
                Calls.IssueSave.editTitle(createdIssue.id(), 1, "edited issue", editor), Saved.class).version())
                .isEqualTo(2);
        assertThat(session.ok("ledger_spec_save",
                Calls.SpecSave.editTitle(createdSpec.id(), 1, "edited spec", editor), Saved.class).version())
                .isEqualTo(2);
    }

}
