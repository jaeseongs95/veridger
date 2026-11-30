// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;

/**
 * S-0008: the owner signed in at the admin console moves an issue, specification, task or criterion to another state.
 * It is the transition of the review tools with the rules of the states, recorded with the owner and the reason; the
 * owner is the exception of the independent-session rule, an agent session is not.
 */
@LedgerServiceTest
class ConsoleTransitionTest {

    private static final OwnerIdentity PERSON = OwnerIdentity.of("passkey:owner");

    private ConsoleTransitionService console(Scenario s) {
        return s.bean(ConsoleTransitionService.class);
    }

    private TransitionResult move(Scenario s, HistoryEntity kind, String id, long version, String to) {
        return console(s).change(PERSON, Scenario.uuid(), kind.token(), id, version, to, Scenario.REASON);
    }

    private String working(HistoryEntity kind) {
        return kind == HistoryEntity.ISSUE ? "OPEN" : "ACTIVE";
    }

    private String reported(HistoryEntity kind) {
        return kind == HistoryEntity.ISSUE ? "RESOLVED" : "COMPLETED";
    }

    /** A record in its reported state at version 2 (an issue with a deliverable). */
    private SaveResult reportedRecord(Scenario s, HistoryEntity kind) {
        SaveResult record = switch (kind) {
            case ISSUE -> s.resolvedIssue("issue");
            case SPEC -> s.newSpec("spec");
            case TASK -> s.newTask("task");
            default -> throw new IllegalArgumentException(kind.name());
        };
        if (kind != HistoryEntity.ISSUE) {
            s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                    s.move(kind.token(), record.id(), 1, "COMPLETED", Scenario.EVIDENCE)));
        }
        return record;
    }

    private String state(Scenario s, HistoryEntity kind, String id) {
        return switch (kind) {
            case ISSUE -> s.issue(id).status().name();
            case SPEC -> s.spec(id).status().name();
            case TASK -> s.task(id).state().name();
            case CRITERION -> s.criterion(id).state().name();
            default -> throw new IllegalArgumentException(kind.name());
        };
    }

    @Test
    @DisplayName("SVC-S0008-01: the choices of each entity are the states its graph allows from where the record is")
    void choices(Scenario s) {
        var console = console(s);
        SaveResult fresh = s.newIssue("fresh");
        var open = console.choices("issue", fresh.id());
        assertThat(open.targets()).containsExactly("NOT_AN_ISSUE", "DISPUTED");
        assertThat(open.state()).isEqualTo("OPEN");
        assertThat(open.version()).isEqualTo(1);
        assertThat(open.reopen()).isNull();

        SaveResult resolved = s.resolvedIssue("resolved");
        assertThat(console.choices("issue", resolved.id()).targets()).containsExactly("OPEN", "VERIFIED",
                "NOT_AN_ISSUE", "DISPUTED");

        assertThat(console.choices("spec", s.newSpec("spec").id()).targets()).containsExactly("DRAFT", "ACTIVE",
                "BLOCKED", "COMPLETED", "CANCELLED");
        assertThat(console.choices("task", s.newTask("task").id()).targets()).containsExactly("ACTIVE", "BLOCKED",
                "COMPLETED", "CANCELLED");
        assertThat(console.choices("criterion", s.newCriterion("1", "m", "c").id()).targets())
                .containsExactly("PLANNED", "ACTIVE", "COMPLETED", "MET", "NOT_MET");

        Expect.failure(() -> console.choices("ticket", "x"), ValidationCode.VALIDATION_FAILED);
        Expect.failure(() -> console.choices("issue", "no-such-issue"), LookupCode.NOT_FOUND);
        Expect.failure(() -> console.choices("spec", "no-such-spec"), LookupCode.NOT_FOUND);
        Expect.failure(() -> console.choices("task", "no-such-task"), LookupCode.NOT_FOUND);
        Expect.failure(() -> console.choices("criterion", "no-such-criterion"), LookupCode.NOT_FOUND);
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("SVC-S0008-02: the owner verifies what is reported, recorded as the reviewer with the owner and the reason")
    void ownerVerifies(HistoryEntity kind, Scenario s) {
        SaveResult record = reportedRecord(s, kind);
        assertThat(console(s).choices(kind.token(), record.id()).targets()).contains("VERIFIED");

        TransitionResult verified = move(s, kind, record.id(), 2, "VERIFIED");

        assertThat(verified.from()).isEqualTo(reported(kind));
        assertThat(verified.to()).isEqualTo("VERIFIED");
        assertThat(verified.version()).isEqualTo(3);
        assertThat(verified.author()).isEqualTo(AuthorId.OWNER.value());
        assertThat(verified.login()).isEqualTo(Channel.REVIEWER.login());
        assertThat(state(s, kind, record.id())).isEqualTo("VERIFIED");
        HistoryEntry row = s.historyRow(verified.historyId());
        assertThat(row.login()).isEqualTo(Channel.REVIEWER.login());
        assertThat(row.authorId().value()).isEqualTo(AuthorId.OWNER.value());
        assertThat(row.reason()).isEqualTo(Scenario.REASON);
        assertThat(row.evidenceUri()).isEqualTo(ConsoleTransitionService.EVIDENCE_PREFIX + PERSON.value());
        assertThat(row.involvesVerification()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("SVC-S0008-03: the same verification by the session that did the work, over MCP, is refused as before")
    void anAgentSessionKeepsTheRule(HistoryEntity kind, Scenario s) {
        SaveResult record = reportedRecord(s, kind);
        s.grant(Scenario.AUTHOR, s.projectId(), "verify");

        Expect.failure(() -> s.bean(ReviewService.class).review(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.move(kind.token(), record.id(), 2, "VERIFIED", Scenario.EVIDENCE))),
                TransitionCode.SAME_SESSION);
        assertThat(state(s, kind, record.id())).isEqualTo(reported(kind));
        // the owner is no session of the work: the console verifies where the agent was refused
        assertThat(move(s, kind, record.id(), 2, "VERIFIED").to()).isEqualTo("VERIFIED");
    }

    @Test
    @DisplayName("SVC-S0008-04: the owner decides a release gate MET, and moves it on without evidence or attachment")
    void criterion(Scenario s) {
        SaveResult gate = s.newCriterion("1", "milestone", "criterion");

        TransitionResult met = move(s, HistoryEntity.CRITERION, gate.id(), 1, "MET");

        assertThat(met.to()).isEqualTo("MET");
        assertThat(s.criterion(gate.id()).state().name()).isEqualTo("MET");
        assertThat(console(s).choices("criterion", gate.id()).reopen()).isEqualTo("ACTIVE");
        assertThat(move(s, HistoryEntity.CRITERION, gate.id(), 2, "ACTIVE").to()).isEqualTo("ACTIVE");
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("SVC-S0008-05: the owner opens a verified record again, and the worker can write and report it again")
    void reopen(HistoryEntity kind, Scenario s) {
        SaveResult record = reportedRecord(s, kind);
        move(s, kind, record.id(), 2, "VERIFIED");
        var choices = console(s).choices(kind.token(), record.id());
        assertThat(choices.reopen()).isEqualTo(working(kind));
        assertThat(choices.targets()).contains(working(kind));
        // while the verdict stands nobody writes to the record
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("title", "edited by the worker");
        Expect.failure(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit(kind.token(), record.id(), 3, fields)), TransitionCode.VERIFIED_ENTITY);
        if (kind == HistoryEntity.ISSUE) {
            Expect.failure(() -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                    s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", record.id(),
                            "code_change", Scenario.ref('c'), Scenario.REASON, "repo/e2e", "more", null, null, null,
                            Boolean.FALSE, null))), TransitionCode.VERIFIED_ENTITY);
        }

        TransitionResult reopened = move(s, kind, record.id(), 3, working(kind));

        assertThat(reopened.from()).isEqualTo("VERIFIED");
        assertThat(reopened.to()).isEqualTo(working(kind));
        assertThat(reopened.author()).isEqualTo(AuthorId.OWNER.value());
        assertThat(s.historyRow(reopened.historyId()).reason()).isEqualTo(Scenario.REASON);
        assertThat(s.historyRow(reopened.historyId()).involvesVerification()).isTrue();
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit(kind.token(), record.id(), 4, fields));
        if (kind == HistoryEntity.ISSUE) {
            s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                    new RecordDeliverableCommand(Scenario.uuid(), "issue", record.id(), "code_change",
                            Scenario.ref('c'), Scenario.REASON, "repo/e2e", "more", null, null, null, Boolean.TRUE,
                            null)));
            assertThat(state(s, kind, record.id())).isEqualTo("RESOLVED");
        }
    }

    @Test
    @DisplayName("SVC-S0008-06: the reason is required; a stale version, an unknown state and a refused move are refused as for an agent")
    void refusals(Scenario s) {
        SaveResult issue = s.resolvedIssue("refusals");
        var console = console(s);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", issue.id(), 2L, "VERIFIED", null),
                ValidationCode.VALIDATION_FAILED);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", issue.id(), 2L, "VERIFIED", "  "),
                ValidationCode.VALIDATION_FAILED);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", issue.id(), 2L, "VERIFIED", "short"),
                ValidationCode.REASON_INVALID);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", issue.id(), 2L, null, Scenario.REASON),
                ValidationCode.VALIDATION_FAILED);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", issue.id(), 2L, "FIXED",
                Scenario.REASON), ValidationCode.VALIDATION_FAILED);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", issue.id(), 1L, "VERIFIED",
                Scenario.REASON), ConflictCode.VERSION_CONFLICT);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", issue.id(), null, "VERIFIED",
                Scenario.REASON), ValidationCode.VALIDATION_FAILED);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", s.issueId(9999), 1L, "OPEN",
                Scenario.REASON), LookupCode.NOT_FOUND);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", issue.id(), 2L, "RESOLVED",
                Scenario.REASON), TransitionCode.TRANSITION_INVALID);
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", issue.id(), 2L, "MERGED",
                Scenario.REASON), TransitionCode.MERGE_TARGET_INVALID);
        assertThat(s.issue(issue.id()).status().name()).isEqualTo("RESOLVED");

        // a record that never reached the reported state cannot be verified: the rules are the rules of the agents
        SaveResult fresh = s.newIssue("fresh");
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", fresh.id(), 1L, "VERIFIED",
                Scenario.REASON), TransitionCode.TRANSITION_INVALID);
        SaveResult task = s.newTask("task");
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "task", task.id(), 1L, "UNKNOWN",
                Scenario.REASON), TransitionCode.TRANSITION_INVALID);
        // an issue without a deliverable cannot be resolved, not even by the owner
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", fresh.id(), 1L, "RESOLVED",
                Scenario.REASON), TransitionCode.DELIVERABLE_REQUIRED);
        assertThat(s.issue(fresh.id()).status().name()).isEqualTo("OPEN");
    }

    @Test
    @DisplayName("SVC-S0008-07: the same operation key answers the same result, and a changed request under it is refused")
    void replay(Scenario s) {
        SaveResult issue = s.resolvedIssue("replay");
        String key = Scenario.uuid();
        var console = console(s);

        TransitionResult first = console.change(PERSON, key, "issue", issue.id(), 2L, "VERIFIED", Scenario.REASON);

        assertThat(console.change(PERSON, key, "issue", issue.id(), 2L, "VERIFIED", Scenario.REASON)).isEqualTo(first);
        Expect.failure(() -> console.change(PERSON, key, "issue", issue.id(), 2L, "OPEN", Scenario.REASON),
                ConflictCode.OPERATION_CONFLICT);
    }

    @Test
    @DisplayName("SVC-S0008-08: the owner verifies at once a record whose return stands (S-0007); after a worker change it is not offered")
    void reversal(Scenario s) {
        SaveResult issue = s.resolvedIssue("reversal");
        String reviewer = s.actorWith("verify");
        s.bean(ReviewService.class).review(reviewer,
                s.withEvidence(reviewer, s.move("issue", issue.id(), 2, "OPEN", Scenario.EVIDENCE)));
        var console = console(s);
        assertThat(console.choices("issue", issue.id()).targets()).contains("VERIFIED", "RESOLVED");

        TransitionResult verified = console.change(PERSON, Scenario.uuid(), "issue", issue.id(), 3L, "VERIFIED",
                Scenario.REASON);

        assertThat(verified.from()).isEqualTo("OPEN");
        assertThat(verified.reviewReversal()).isTrue();
        assertThat(verified.login()).isEqualTo(Channel.REVIEWER.login());

        SaveResult edited = s.resolvedIssue("edited");
        s.bean(ReviewService.class).review(reviewer,
                s.withEvidence(reviewer, s.move("issue", edited.id(), 2, "OPEN", Scenario.EVIDENCE)));
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("title", "edited after the return");
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", edited.id(), 3, fields));
        assertThat(console.choices("issue", edited.id()).targets()).doesNotContain("VERIFIED");
        Expect.failure(() -> console.change(PERSON, Scenario.uuid(), "issue", edited.id(), 4L, "VERIFIED",
                Scenario.REASON), TransitionCode.TRANSITION_INVALID);
    }

    @Test
    @DisplayName("SVC-S0008-09: the owner needs no grant and is no author of the work, so the console works on any project")
    void noGrantIsNeeded(Scenario s) {
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "issue_create", "issue_update");
        Map<String, String> fields = s.issueFields("elsewhere");
        fields.put("project_id", other);
        SaveResult issue = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, fields));

        assertThat(move(s, HistoryEntity.ISSUE, issue.id(), 1, "DISPUTED").to()).isEqualTo("DISPUTED");
        assertThat(s.bean(ConsoleTransitionService.class).choices("issue", issue.id()).state()).isEqualTo("DISPUTED");
    }
}
