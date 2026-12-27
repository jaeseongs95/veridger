// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.read.AdrReadService.AdrDetail;
import org.veridger.application.read.AdrReadService.ChainEntry;
import org.veridger.application.read.AdrReadService.ListQuery;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.GetWithDetailsService;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.Page;
import org.veridger.application.read.SearchService;
import org.veridger.application.read.SearchService.SearchQuery;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrSaveCommand.LinkInput;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.WriteResult.AdrResult;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;

/**
 * ADR-10 to ADR-21: architecture decision records through the services, on the database: numbering, editing a proposed
 * record, deciding it (server time), the immutability of a decided record, the moves the status allows, superseding in both
 * forms with both ends written in one call, links, grants, the decision of the owner at the console, and the reads (list,
 * detail with the chain, ledger_get, search, history).
 */
@VeridgerKind("INT")
@LedgerServiceTest
class AdrTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("token:owner");

    private static AdrSaveCommand create(Scenario s, String title) {
        return new AdrSaveCommand(Scenario.uuid(), null, null, s.projectId(), title, "the context", "the decision",
                null, null, null, null, null, null, null, null, Scenario.REASON);
    }

    private static AdrSaveCommand createAs(Scenario s, String title, @Nullable String status,
            @Nullable List<String> supersedes, @Nullable List<LinkInput> links) {
        return new AdrSaveCommand(Scenario.uuid(), null, null, s.projectId(), title, "the context", "the decision",
                null, null, null, null, status, supersedes, null, links, Scenario.REASON);
    }

    private static AdrSaveCommand status(String id, long version, String status) {
        return new AdrSaveCommand(Scenario.uuid(), id, version, null, null, null, null, null, null, null, null, status,
                null, null, null, Scenario.REASON);
    }

    private static AdrSaveCommand edit(String id, long version, @Nullable String title, @Nullable String context) {
        return new AdrSaveCommand(Scenario.uuid(), id, version, null, title, context, null, null, null, null, null,
                null, null, null, null, Scenario.REASON);
    }

    private static AdrSaveCommand links(String id, long version, LinkInput... links) {
        return new AdrSaveCommand(Scenario.uuid(), id, version, null, null, null, null, null, null, null, null, null,
                null, null, List.of(links), Scenario.REASON);
    }

    private static Adr row(Scenario s, String id) {
        return s.bean(AdrRepository.class).findById(AdrId.of(id)).orElseThrow();
    }

    private static ErrorCode refused(Runnable call) {
        LedgerException thrown = catchThrowableOfType(LedgerException.class, call::run);
        assertThat(thrown).as("the call is refused").isNotNull();
        return thrown.code();
    }

    private static AdrService adrs(Scenario s) {
        return s.bean(AdrService.class);
    }

    private static AdrResult accepted(Scenario s, String title) {
        return adrs(s).save(Scenario.AUTHOR, createAs(s, title, "ACCEPTED", null, null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7992")
    @Test
    @DisplayName("ADR-10: a new record gets the next number of its project and starts PROPOSED at version 1 with a CREATE row in the history of its project; the same operation key replays the answer")
    void createNumbersTheRecordAndWritesItsHistory(Scenario s) {
        AdrSaveCommand first = create(s, "Use PostgreSQL");
        AdrResult one = adrs(s).save(Scenario.AUTHOR, first);
        AdrResult two = adrs(s).save(Scenario.AUTHOR, create(s, "Keep ANSI SQL"));

        assertThat(one.id()).isEqualTo(s.code() + "-ADR-0001");
        assertThat(two.id()).isEqualTo(s.code() + "-ADR-0002");
        assertThat(one.adrStatus()).isEqualTo("PROPOSED");
        assertThat(one.version()).isEqualTo(1);
        assertThat(one.entity()).isEqualTo("adr");
        assertThat(one.projectId()).isEqualTo(s.projectId());
        assertThat(one.superseded()).isEmpty();
        Adr stored = row(s, one.id());
        assertThat(stored.title()).isEqualTo("Use PostgreSQL");
        assertThat(stored.decidedAt()).isNull();
        assertThat(stored.createdBy()).isEqualTo(Scenario.AUTHOR);
        HistoryEntry created = s.history(HistoryEntity.ADR, one.id()).getFirst();
        assertThat(created.op()).isEqualTo(HistoryOp.CREATE);
        assertThat(created.projectId()).isEqualTo(s.projectId());
        assertThat(created.id()).isEqualTo(one.historyId());

        AdrResult replay = adrs(s).save(Scenario.AUTHOR, first);
        assertThat(replay.id()).isEqualTo(one.id());
        assertThat(s.bean(AdrRepository.class).count(new AdrRepository.Filter(
                org.veridger.domain.value.ProjectId.of(s.projectId()), null, null))).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7993")
    @Test
    @DisplayName("ADR-11: a proposed record changes its title and text; an empty text clears it; a call that changes nothing, a stale version, a move to another project and an unknown record are refused")
    void aProposedRecordIsEdited(Scenario s) {
        AdrResult created = adrs(s).save(Scenario.AUTHOR, create(s, "Draft"));

        AdrResult edited = adrs(s).save(Scenario.AUTHOR, edit(created.id(), 1, "Draft 2", ""));
        assertThat(edited.version()).isEqualTo(2);
        assertThat(row(s, created.id()).title()).isEqualTo("Draft 2");
        assertThat(row(s, created.id()).context()).isNull();
        HistoryEntry row = s.history(HistoryEntity.ADR, created.id()).getLast();
        assertThat(row.op()).isEqualTo(HistoryOp.EDIT);
        assertThat(row.beforeData()).isNotNull();
        assertThat(s.changes(Objects.requireNonNull(row.id())).entries()).containsOnlyKeys("title", "context");

        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, edit(created.id(), 2, "Draft 2", null))))
                .isEqualTo(TransitionCode.NOTHING_CHANGES);
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, edit(created.id(), 1, "Draft 3", null))))
                .isEqualTo(ConflictCode.VERSION_CONFLICT);
        String other = s.otherProject();
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), created.id(), 2L,
                other, null, null, null, null, null, null, null, null, null, null, null, Scenario.REASON))))
                .isEqualTo(TransitionCode.PROJECT_MOVE_FORBIDDEN);
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, edit(s.code() + "-ADR-0099", 1, "X", null))))
                .isEqualTo(LookupCode.NOT_FOUND);
        assertThat(row(s, created.id()).version()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7994")
    @Test
    @DisplayName("ADR-12: accepting records the server time as the decision; the title and each part of the text of an accepted record are refused with ADR_DECIDED and nothing changes; owner, links and milestones still change")
    void anAcceptedRecordIsImmutable(Scenario s) {
        AdrResult created = adrs(s).save(Scenario.AUTHOR, create(s, "Decide me"));
        Instant decision = TestClock.START.plusSeconds(3600);
        s.ctx().clock().set(decision);
        AdrResult accepted = adrs(s).save(Scenario.AUTHOR, status(created.id(), 1, "ACCEPTED"));
        assertThat(accepted.adrStatus()).isEqualTo("ACCEPTED");
        assertThat(row(s, created.id()).decidedAt()).isEqualTo(decision);
        HistoryEntry moved = s.history(HistoryEntity.ADR, created.id()).getLast();
        assertThat(moved.op()).isEqualTo(HistoryOp.TRANSITION);
        assertThat(moved.fromState()).isEqualTo("PROPOSED");
        assertThat(moved.toState()).isEqualTo("ACCEPTED");
        assertThat(s.changes(Objects.requireNonNull(moved.id())).entries()).containsKeys("status", "decided_at");

        List<AdrSaveCommand> edits = List.of(
                edit(created.id(), 2, "New title", null),
                edit(created.id(), 2, null, "new context"),
                new AdrSaveCommand(Scenario.uuid(), created.id(), 2L, null, null, null, "new", null, null, null, null,
                        null, null, null, null, Scenario.REASON),
                new AdrSaveCommand(Scenario.uuid(), created.id(), 2L, null, null, null, null, "new", null, null, null,
                        null, null, null, null, Scenario.REASON),
                new AdrSaveCommand(Scenario.uuid(), created.id(), 2L, null, null, null, null, null, "new", null, null,
                        null, null, null, null, Scenario.REASON),
                edit(created.id(), 2, null, ""));
        for (AdrSaveCommand change : edits) {
            assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, change))).isEqualTo(TransitionCode.ADR_DECIDED);
        }
        Adr kept = row(s, created.id());
        assertThat(kept.title()).isEqualTo("Decide me");
        assertThat(kept.context()).isEqualTo("the context");
        assertThat(kept.version()).isEqualTo(2);

        AdrResult owned = adrs(s).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), created.id(), 2L, null,
                null, null, null, null, null, Scenario.REVIEWER, null, null, null, null, null, Scenario.REASON));
        assertThat(owned.version()).isEqualTo(3);
        assertThat(row(s, created.id()).ownerActorId()).isEqualTo(Scenario.REVIEWER);
        assertThat(row(s, created.id()).decidedAt()).isEqualTo(decision);
        String issue = s.newIssue("linked issue").id();
        AdrResult linked = adrs(s).save(Scenario.AUTHOR, links(created.id(), 3, new LinkInput("issue", issue, null)));
        assertThat(linked.version()).as("a link does not write the row").isEqualTo(3);
        assertThat(s.bean(AdrRepository.class).links(AdrId.of(created.id()))).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7995")
    @Test
    @DisplayName("ADR-13: the status moves PROPOSED to ACCEPTED or REJECTED and ACCEPTED to DEPRECATED; a rejected record never opens again, no record goes back to PROPOSED, and SUPERSEDED and DEPRECATED are final")
    void theStatusMovesOnlyForward(Scenario s) {
        AdrResult rejected = adrs(s).save(Scenario.AUTHOR, createAs(s, "No", "REJECTED", null, null));
        assertThat(row(s, rejected.id()).status()).isEqualTo(AdrStatus.REJECTED);
        assertThat(row(s, rejected.id()).decidedAt()).isNotNull();
        for (String to : List.of("PROPOSED", "ACCEPTED", "DEPRECATED")) {
            assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, status(rejected.id(), 2, to)))).as(to)
                    .isEqualTo(TransitionCode.TRANSITION_INVALID);
        }
        AdrResult accepted = accepted(s, "Yes");
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, status(accepted.id(), 2, "PROPOSED"))))
                .isEqualTo(TransitionCode.TRANSITION_INVALID);
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, status(accepted.id(), 2, "REJECTED"))))
                .isEqualTo(TransitionCode.TRANSITION_INVALID);
        AdrResult deprecated = adrs(s).save(Scenario.AUTHOR, status(accepted.id(), 2, "DEPRECATED"));
        assertThat(deprecated.adrStatus()).isEqualTo("DEPRECATED");
        for (String to : List.of("PROPOSED", "ACCEPTED", "REJECTED")) {
            assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, status(accepted.id(), 3, to)))).as(to)
                    .isEqualTo(TransitionCode.TRANSITION_INVALID);
        }
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, status(accepted.id(), 3, "DEPRECATED"))))
                .as("the same status is no change").isEqualTo(TransitionCode.NOTHING_CHANGES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7996")
    @Test
    @DisplayName("ADR-14: a new record accepted with supersedes=[A, B] moves A and B to SUPERSEDED by it in the same call, with a history row on each; a record superseded already, one not accepted, and one of another project are refused and change nothing")
    void supersedesWritesBothEnds(Scenario s) {
        AdrResult a = accepted(s, "A");
        AdrResult b = accepted(s, "B");
        AdrResult proposed = adrs(s).save(Scenario.AUTHOR, create(s, "Still proposed"));

        AdrResult c = adrs(s).save(Scenario.AUTHOR, createAs(s, "C", "ACCEPTED", List.of(b.id(), a.id()), null));
        assertThat(c.superseded()).containsExactly(a.id(), b.id());
        for (AdrResult old : List.of(a, b)) {
            Adr stored = row(s, old.id());
            assertThat(stored.status()).isEqualTo(AdrStatus.SUPERSEDED);
            assertThat(stored.supersededBy()).isEqualTo(AdrId.of(c.id()));
            assertThat(stored.version()).isEqualTo(3);
            HistoryEntry moved = s.history(HistoryEntity.ADR, old.id()).getLast();
            assertThat(moved.toState()).isEqualTo("SUPERSEDED");
            assertThat(moved.operationKey()).isEqualTo(s.history(HistoryEntity.ADR, c.id()).getLast().operationKey());
        }
        assertThat(row(s, c.id()).status()).isEqualTo(AdrStatus.ACCEPTED);

        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, createAs(s, "D", "ACCEPTED", List.of(a.id()), null))))
                .as("a record is never superseded twice").isEqualTo(TransitionCode.ADR_NOT_ACCEPTED);
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, createAs(s, "E", "ACCEPTED", List.of(proposed.id()),
                null)))).isEqualTo(TransitionCode.ADR_NOT_ACCEPTED);
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, createAs(s, "F", null, List.of(c.id()), null))))
                .as("a record that stays proposed supersedes nothing").isEqualTo(TransitionCode.ADR_NOT_ACCEPTED);
        assertThatThrownBy(() -> adrs(s).save(Scenario.AUTHOR, createAs(s, "G", "REJECTED", List.of(c.id()), null)))
                .satisfies(refusal("supersedes", ValidationReason.EXISTS_ONLY_FOR, "status ACCEPTED"));
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "spec");
        AdrResult foreign = adrs(s).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), null, null, other,
                "Foreign", null, null, null, null, null, null, "ACCEPTED", null, null, null, Scenario.REASON));
        assertThatThrownBy(() -> adrs(s).save(Scenario.AUTHOR, createAs(s, "H", "ACCEPTED", List.of(foreign.id()),
                null)))
                .satisfies(refusal("supersedes", ValidationReason.MUST_MATCH, s.projectId()));
        assertThat(row(s, foreign.id()).status()).isEqualTo(AdrStatus.ACCEPTED);
        assertThat(row(s, c.id()).status()).isEqualTo(AdrStatus.ACCEPTED);
        assertThat(s.bean(AdrRepository.class).count(new AdrRepository.Filter(
                org.veridger.domain.value.ProjectId.of(s.projectId()), null, null)))
                .as("no refused call left a record").isEqualTo(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10082")
    @Test
    @DisplayName("a call that fails at its last step leaves nothing of the steps before it: no record, no change of the record "
            + "it supersedes, no history, no receipt, no use of the grant; the same call sent again writes all of it")
    void aCallThatFailsAtItsLastStepLeavesNothing(Scenario s) {
        String actor = s.actorWith("spec");
        AdrResult old = accepted(s, "The decision so far");
        Adr oldBefore = row(s, old.id());
        String issue = s.issueId(1);
        AdrSaveCommand replaces = createAs(s, "The new decision", "ACCEPTED", List.of(old.id()),
                List.of(new LinkInput("issue", issue, null)));
        long history = s.historyCount();
        long issuedHistoryNumber = s.historyIssuedNo();

        // the issue does not exist yet: it is looked up after both records and their history are written
        assertThat(refused(() -> adrs(s).save(actor, replaces))).isEqualTo(LookupCode.NOT_FOUND);

        assertThat(s.bean(AdrRepository.class).findById(AdrId.of(s.code() + "-ADR-0002"))).isEmpty();
        assertThat(row(s, old.id())).isEqualTo(oldBefore);
        assertThat(s.historyCount()).isEqualTo(history);
        assertThat(s.historyIssuedNo()).isEqualTo(issuedHistoryNumber);
        assertThat(s.requestReceiptCountForKey(replaces.operationKey())).isZero();
        assertThat(s.bean(SessionGrantRepository.class).findByActiveKey(SessionGrant.liveKey(AuthorId.of(actor),
                ProjectId.of(s.projectId()), Scope.ADR_CREATE)).orElseThrow().lastUsedAt()).isNull();

        assertThat(s.newIssue("The issue to link").id()).isEqualTo(issue);
        AdrResult written = adrs(s).save(actor, replaces);

        assertThat(written.id()).as("the refused call kept no number").isEqualTo(s.code() + "-ADR-0002");
        assertThat(row(s, old.id()).supersededBy()).isEqualTo(AdrId.of(written.id()));
        assertThat(s.requestReceiptCountForKey(replaces.operationKey())).isOne();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7997")
    @Test
    @DisplayName("ADR-15: moving A to SUPERSEDED with superseded_by=B records B on A only when B is an accepted record of the project; superseded_by without SUPERSEDED, SUPERSEDED without it, and A itself are refused")
    void supersededByNamesTheAcceptedSuccessor(Scenario s) {
        AdrResult a = accepted(s, "A");
        AdrResult proposed = adrs(s).save(Scenario.AUTHOR, create(s, "Proposed"));
        AdrResult b = accepted(s, "B");
        AdrSaveCommand byProposed = new AdrSaveCommand(Scenario.uuid(), a.id(), 2L, null, null, null, null, null, null,
                null, null, "SUPERSEDED", null, proposed.id(), null, Scenario.REASON);
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, byProposed))).isEqualTo(TransitionCode.ADR_NOT_ACCEPTED);
        assertThatThrownBy(() -> adrs(s).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), a.id(), 2L, null,
                null, null, null, null, null, null, null, "SUPERSEDED", null, null, null, Scenario.REASON)))
                .satisfies(refusal("superseded_by", ValidationReason.SET_EXACTLY_WHEN_STATUS_IS, "SUPERSEDED"));
        assertThatThrownBy(() -> adrs(s).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), a.id(), 2L, null,
                null, null, null, null, null, null, null, "DEPRECATED", null, b.id(), null, Scenario.REASON)))
                .satisfies(refusal("superseded_by", ValidationReason.SET_EXACTLY_WHEN_STATUS_IS, "SUPERSEDED"));
        assertThatThrownBy(() -> adrs(s).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), a.id(), 2L, null,
                null, null, null, null, null, null, null, "SUPERSEDED", null, a.id(), null, Scenario.REASON)))
                .satisfies(refusal("superseded_by", ValidationReason.MUST_DIFFER_FROM, "id"));

        AdrResult superseded = adrs(s).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), a.id(), 2L, null,
                null, null, null, null, null, null, null, "SUPERSEDED", null, b.id(), null, Scenario.REASON));
        assertThat(superseded.adrStatus()).isEqualTo("SUPERSEDED");
        assertThat(row(s, a.id()).supersededBy()).isEqualTo(AdrId.of(b.id()));
        assertThat(row(s, b.id()).version()).as("the successor row is not written").isEqualTo(2);
        assertThat(s.changes(Objects.requireNonNull(s.history(HistoryEntity.ADR, a.id()).getLast().id())).entries())
                .containsKeys("status", "superseded_by");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7998")
    @Test
    @DisplayName("ADR-16: links to an issue, a specification and a task of the project and to an active milestone are added and removed with ADR_LINK and ADR history rows; a target of another project, a closed milestone, an unknown kind and a repeated link are refused")
    void linksChangeInAnyStatus(Scenario s) {
        AdrResult adr = accepted(s, "Linked");
        String issue = s.newIssue("i").id();
        String spec = s.newSpec("sp").id();
        String task = s.newTask("t").id();
        s.ensureMilestone("M1");
        AdrResult added = adrs(s).save(Scenario.AUTHOR, links(adr.id(), 2, new LinkInput("issue", issue, null),
                new LinkInput("spec", spec, false), new LinkInput("task", task, null),
                new LinkInput("milestone", "M1", null)));
        assertThat(added.version()).isEqualTo(2);
        AdrDetail detail = s.bean(AdrReadService.class).detail(adr.id());
        assertThat(detail.links()).extracting(AdrReadService.LinkView::kind).containsExactly("issue", "spec", "task");
        assertThat(detail.milestones()).extracting(DetailService.MilestoneRef::name).containsExactly("M1");
        assertThat(detail.milestones()).extracting(DetailService.MilestoneRef::milestoneId).doesNotContainNull();
        List<HistoryEntry> linkRows = s.bean(org.veridger.database.repository.HistoryRepository.class)
                .findByEntityAndEntityIdOrderById(HistoryEntity.ADR_LINK, adr.id() + "|issue:" + issue);
        assertThat(linkRows).singleElement().satisfies(row -> {
            assertThat(row.op()).isEqualTo(HistoryOp.LINK);
            assertThat(row.ownerKey()).isEqualTo(adr.id());
        });
        assertThat(s.history(HistoryEntity.ADR, adr.id()).getLast().op()).isEqualTo(HistoryOp.LINK);

        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, links(adr.id(), 2, new LinkInput("issue", issue, null)))))
                .as("a link that is there already changes nothing").isEqualTo(TransitionCode.NOTHING_CHANGES);
        adrs(s).save(Scenario.AUTHOR, links(adr.id(), 2, new LinkInput("spec", spec, true),
                new LinkInput("milestone", "M1", true)));
        assertThat(s.bean(AdrReadService.class).detail(adr.id()).links()).extracting(AdrReadService.LinkView::kind)
                .containsExactly("issue", "task");
        assertThat(s.bean(AdrReadService.class).detail(adr.id()).milestones()).isEmpty();

        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "issue");
        String foreignIssue = s.bean(org.veridger.application.write.SaveService.class).save(Scenario.AUTHOR,
                s.create("issue", null, withProject(s.issueFields("foreign"), other))).id();
        assertThatThrownBy(() -> adrs(s).save(Scenario.AUTHOR, links(adr.id(), 2,
                new LinkInput("issue", foreignIssue, null))))
                .satisfies(refusal("links", ValidationReason.MUST_MATCH, s.projectId()));
        s.ensureMilestone("M2");
        String m2 = s.bean(MilestoneService.class).list(s.projectId(), true).stream()
                .filter(m -> "M2".equals(m.name())).findFirst().orElseThrow().id();
        s.bean(MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(m2), MilestoneStatus.CLOSED, true, TestOwners.OWNER);
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, links(adr.id(), 2,
                new LinkInput("milestone", "M2", null))))).isEqualTo(TransitionCode.MILESTONE_NOT_ACTIVE);
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR, links(adr.id(), 2,
                new LinkInput("milestone", "nope", null))))).isEqualTo(LookupCode.NOT_FOUND);
        assertThatThrownBy(() -> adrs(s).save(Scenario.AUTHOR, links(adr.id(), 2,
                new LinkInput("criterion", "X", null))))
                .satisfies(refusal("links.kind", ValidationReason.UNKNOWN_VALUE, "criterion"));
        assertThatThrownBy(() -> adrs(s).save(Scenario.AUTHOR, links(adr.id(), 2,
                new LinkInput("issue", issue, null), new LinkInput("issue", issue, true))))
                .satisfies(refusal("links", ValidationReason.MUST_DIFFER_FROM, "issue:" + issue));
        assertThatThrownBy(() -> adrs(s).save(Scenario.AUTHOR, links(adr.id(), 2, new LinkInput(null, issue, null))))
                .satisfies(refusal("links", ValidationReason.REQUIRED));
    }

    private static Map<String, String> withProject(Map<String, String> fields, String project) {
        java.util.LinkedHashMap<String, String> copy = new java.util.LinkedHashMap<>(fields);
        copy.put("project_id", project);
        return copy;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7999")
    @Test
    @DisplayName("ADR-17: adr_create alone writes a proposed record; deciding at creation, superseding, linking and every change of a record need adr_update; a session without grants writes nothing")
    void approvalNeedsTheUpdateGrant(Scenario s) {
        String creator = s.actorWith("adr_create");
        String updater = s.actorWith("adr_update");
        AdrResult proposed = adrs(s).save(creator, create(s, "Mine"));
        assertThat(proposed.adrStatus()).isEqualTo("PROPOSED");
        Consumer<AdrSaveCommand> refusedForCreator = command -> assertThat(refused(() -> adrs(s).save(creator, command)))
                .isEqualTo(TrustCode.SESSION_NOT_GRANTED);
        refusedForCreator.accept(createAs(s, "Decided", "ACCEPTED", null, null));
        refusedForCreator.accept(createAs(s, "Rejected", "REJECTED", null, null));
        refusedForCreator.accept(status(proposed.id(), 1, "ACCEPTED"));
        refusedForCreator.accept(edit(proposed.id(), 1, "Mine 2", null));
        refusedForCreator.accept(createAs(s, "Linked", null, null, List.of(new LinkInput("milestone", "M", null))));
        assertThat(refused(() -> adrs(s).save(updater, create(s, "Not mine")))).isEqualTo(TrustCode.SESSION_NOT_GRANTED);
        assertThat(refused(() -> adrs(s).save(Scenario.NOGRANT, create(s, "Nobody"))))
                .isEqualTo(TrustCode.SESSION_NOT_GRANTED);

        AdrResult decided = adrs(s).save(updater, status(proposed.id(), 1, "ACCEPTED"));
        assertThat(decided.adrStatus()).isEqualTo("ACCEPTED");
        assertThat(decided.author()).isEqualTo(updater);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8000")
    @Test
    @DisplayName("ADR-18: the owner accepts, rejects and deprecates at the console with a reason as the reviewer; superseding, a reason or target that is missing and a stale version are refused there")
    void theOwnerDecidesAtTheConsole(Scenario s) {
        AdrService service = adrs(s);
        AdrResult one = service.save(Scenario.AUTHOR, create(s, "One"));
        AdrResult two = service.save(Scenario.AUTHOR, create(s, "Two"));
        assertThat(AdrService.consoleTargets(AdrStatus.PROPOSED)).containsExactly(AdrStatus.ACCEPTED,
                AdrStatus.REJECTED);
        assertThat(AdrService.consoleTargets(AdrStatus.ACCEPTED)).containsExactly(AdrStatus.DEPRECATED);
        assertThat(AdrService.consoleTargets(AdrStatus.SUPERSEDED)).isEmpty();

        AdrResult accepted = service.change(OWNER, Scenario.uuid(), one.id(), 1L, "ACCEPTED", "the owner decided it");
        assertThat(accepted.adrStatus()).isEqualTo("ACCEPTED");
        HistoryEntry row = s.history(HistoryEntity.ADR, one.id()).getLast();
        assertThat(row.authorId().value()).isEqualTo("user:owner");
        assertThat(row.login()).isEqualTo("ledger_reviewer");
        assertThat(row.reason()).isEqualTo("the owner decided it");
        service.change(OWNER, Scenario.uuid(), two.id(), 1L, "REJECTED", "the owner refused it");
        assertThat(row(s, two.id()).status()).isEqualTo(AdrStatus.REJECTED);
        assertThatThrownBy(() -> service.change(OWNER, Scenario.uuid(), one.id(), 2L, "SUPERSEDED", "replace it now"))
                .satisfies(refusal("superseded_by", ValidationReason.SET_EXACTLY_WHEN_STATUS_IS, "SUPERSEDED"));
        assertThatThrownBy(() -> service.change(OWNER, Scenario.uuid(), one.id(), 2L, null, "no target given"))
                .satisfies(refusal("to", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.change(OWNER, Scenario.uuid(), one.id(), 2L, "DEPRECATED", " "))
                .satisfies(refusal("reason", ValidationReason.REQUIRED));
        assertThat(refused(() -> service.change(OWNER, Scenario.uuid(), one.id(), 2L, "DEPRECATED", "\t")))
                .isEqualTo(ValidationCode.REASON_INVALID);
        assertThatThrownBy(() -> service.change(OWNER, Scenario.uuid(), one.id(), 2L, "\t", "a target that does not show"))
                .satisfies(refusal("to", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThat(refused(() -> service.change(OWNER, Scenario.uuid(), one.id(), 1L, "DEPRECATED",
                "a stale version of it"))).isEqualTo(ConflictCode.VERSION_CONFLICT);
        service.change(OWNER, Scenario.uuid(), one.id(), 2L, "DEPRECATED", "the owner retired it");
        assertThat(row(s, one.id()).status()).isEqualTo(AdrStatus.DEPRECATED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8001")
    @Test
    @DisplayName("ADR-19: the list shows the records in force or proposed by default, newest number first, pages with a cursor, and narrows by status and text; a bad status and a missing project are refused")
    void theListFiltersAndPages(Scenario s) {
        AdrResult a = accepted(s, "Alpha decision");
        AdrResult b = adrs(s).save(Scenario.AUTHOR, create(s, "Beta proposal"));
        AdrResult c = adrs(s).save(Scenario.AUTHOR, createAs(s, "Gamma", "REJECTED", null, null));
        AdrResult d = adrs(s).save(Scenario.AUTHOR, createAs(s, "Delta", "ACCEPTED", List.of(a.id()), null));
        AdrReadService reads = s.bean(AdrReadService.class);

        Page<AdrReadService.AdrItem> valid = reads.list(new ListQuery(s.projectId(), null, null, 1, null));
        assertThat(valid.items()).extracting(AdrReadService.AdrItem::id).containsExactly(d.id());
        assertThat(valid.matchingCount()).isEqualTo(2);
        Page<AdrReadService.AdrItem> next = reads.list(new ListQuery(s.projectId(), "VALID", null, 1,
                valid.nextCursor()));
        assertThat(next.items()).extracting(AdrReadService.AdrItem::id).containsExactly(b.id());
        assertThat(next.truncated()).isFalse();
        assertThat(reads.list(new ListQuery(s.projectId(), "all", null, 10, null)).items())
                .extracting(AdrReadService.AdrItem::id).containsExactly(d.id(), c.id(), b.id(), a.id());
        Page<AdrReadService.AdrItem> superseded = reads.list(new ListQuery(s.projectId(), "superseded", null, 10,
                null));
        assertThat(superseded.items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(a.id());
            assertThat(item.supersededBy()).isEqualTo(d.id());
            assertThat(item.decidedAt()).isNotNull();
        });
        assertThat(reads.list(new ListQuery(s.projectId(), "all", "  gamma ", 10, null)).items())
                .extracting(AdrReadService.AdrItem::id).containsExactly(c.id());
        assertThatThrownBy(() -> reads.list(new ListQuery(s.projectId(), "open", null, 10, null)))
                .satisfies(refusal("status", ValidationReason.UNKNOWN_VALUE, "OPEN"));
        assertThatThrownBy(() -> reads.list(new ListQuery(" ", null, null, 10, null)))
                .satisfies(refusal("project", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> reads.list(new ListQuery("\t", null, null, 10, null)))
                .satisfies(refusal("project", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> reads.list(new ListQuery(s.projectId(), "\t", null, 10, null)))
                .satisfies(refusal("status", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> reads.list(new ListQuery(s.projectId(), null, "x".repeat(301), 10, null)))
                .satisfies(refusal("query", ValidationReason.MUST_BE_AT_MOST_CHARS, "300"));
        assertThatThrownBy(() -> reads.list(new ListQuery(s.projectId(), "all", null, 1, valid.nextCursor())))
                .as("a cursor of another filter").satisfies(refusal("cursor", ValidationReason.CURSOR_OTHER_FILTERS));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8002")
    @Test
    @DisplayName("ADR-20: the detail of a record in the middle of a chain shows the records it replaced before it and the ones that replaced it after it, with the last accepted record as the decision in force; a record that supersedes two shows both; an unknown id is NOT_FOUND and find answers empty for a text that is no id")
    void theDetailShowsTheChain(Scenario s) {
        AdrResult a = accepted(s, "A");
        AdrResult b = accepted(s, "B");
        AdrResult c = adrs(s).save(Scenario.AUTHOR, createAs(s, "C", "ACCEPTED", List.of(a.id(), b.id()), null));
        AdrResult d = adrs(s).save(Scenario.AUTHOR, createAs(s, "D", "ACCEPTED", List.of(c.id()), null));
        AdrReadService reads = s.bean(AdrReadService.class);

        AdrDetail middle = reads.detail(c.id());
        assertThat(middle.chain().entries()).extracting(ChainEntry::id, ChainEntry::depth).containsExactly(
                org.assertj.core.groups.Tuple.tuple(b.id(), -1), org.assertj.core.groups.Tuple.tuple(a.id(), -1),
                org.assertj.core.groups.Tuple.tuple(c.id(), 0), org.assertj.core.groups.Tuple.tuple(d.id(), 1));
        assertThat(middle.chain().current()).isEqualTo(d.id());
        assertThat(middle.chain().truncated()).isFalse();
        assertThat(middle.supersedes()).containsExactly(a.id(), b.id());
        assertThat(middle.supersededBy()).isEqualTo(d.id());
        assertThat(middle.recentChanges()).isNotEmpty();
        AdrDetail first = reads.detail(a.id());
        assertThat(first.chain().entries()).extracting(ChainEntry::id).containsExactly(a.id(), c.id(), d.id());
        AdrResult e = adrs(s).save(Scenario.AUTHOR, status(d.id(), 2, "DEPRECATED"));
        assertThat(reads.detail(a.id()).chain().current()).as("the end of the chain is not in force").isNull();
        assertThat(e.adrStatus()).isEqualTo("DEPRECATED");

        assertThat(refused(() -> reads.detail(s.code() + "-ADR-0404"))).isEqualTo(LookupCode.NOT_FOUND);
        assertThat(reads.find("not an id")).isEmpty();
        assertThat(reads.find(s.code() + "-ADR-0404")).isEmpty();
        assertThat(reads.find(a.id())).isPresent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8003")
    @Test
    @DisplayName("ADR-21: ledger_get finds records with their state and version and details them, search finds them by keyword with kind adr, and the history of the project and of a milestone holds their rows")
    void theReadsOfTheLedgerSeeRecords(Scenario s) {
        s.ensureMilestone("M-ADR");
        AdrResult adr = adrs(s).save(Scenario.AUTHOR, createAs(s, "Searchable decision zebra", null, null,
                List.of(new LinkInput("milestone", "M-ADR", null))));
        String issue = s.newIssue("ordinary issue").id();

        var got = s.bean(GetWithDetailsService.class).get(List.of(adr.id(), issue, s.code() + "-ADR-0404"), true);
        assertThat(got.result().items()).filteredOn(item -> item.id().equals(adr.id())).singleElement()
                .satisfies(item -> {
                    assertThat(item.entity()).isEqualTo("adr");
                    assertThat(item.state()).isEqualTo("PROPOSED");
                    assertThat(item.version()).isEqualTo(1);
                    assertThat(item.projectId()).isEqualTo(s.projectId());
                });
        assertThat(got.result().notFound()).containsExactly(s.code() + "-ADR-0404");
        assertThat(got.adrs()).extracting(AdrDetail::id).containsExactly(adr.id());
        assertThat(s.bean(GetWithDetailsService.class).get(List.of(adr.id()), false).adrs()).isNull();

        var hits = s.bean(SearchService.class).search(new SearchQuery(s.projectId(), List.of("adr"), List.of("zebra"),
                null, null, null, null, 10, null));
        assertThat(hits.items()).singleElement().satisfies(hit -> {
            assertThat(hit.entity()).isEqualTo("adr");
            assertThat(hit.id()).isEqualTo(adr.id());
            assertThat(hit.state()).isEqualTo("PROPOSED");
        });
        assertThat(s.bean(SearchService.class).search(new SearchQuery(s.projectId(), null, List.of("zebra"), null,
                List.of("PROPOSED"), null, null, 10, null)).items()).isEmpty();
        assertThat(s.bean(SearchService.class).search(new SearchQuery(s.projectId(), List.of("adr"), null, null, null,
                null, null, 10, null, "M-ADR")).items()).extracting(SearchService.Hit::id).containsExactly(adr.id());

        HistoryService history = s.bean(HistoryService.class);
        assertThat(history.history(new HistoryQuery(null, null, null, "adr", null, s.projectId(), null, null, null,
                null, null, 50, null)).items()).extracting(HistoryService.HistoryView::entityId).contains(adr.id());
        assertThat(history.history(new HistoryQuery(null, null, null, null, null, s.projectId(), null, null, null,
                null, null, 50, null, "M-ADR")).items()).extracting(HistoryService.HistoryView::entityId)
                .contains(adr.id()).doesNotContain(issue);
    }
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8004")
    @Test
    @DisplayName("ADR-49: ledger_correct, alone or in a batch, marks a history row of a decision record or of its link as erroneous only for a session that holds adr_update in the project of the record, as for the rows of the other records; the record itself is unchanged")
    void correctingARowOfARecordNeedsTheUpdateGrant(Scenario s) {
        String issue = s.newIssue("linked").id();
        AdrResult created = adrs(s).save(Scenario.AUTHOR,
                createAs(s, "Corrected", null, null, List.of(new LinkInput("issue", issue, null))));
        HistoryEntry createRow = s.history(HistoryEntity.ADR, created.id()).getFirst();
        HistoryEntry linkRow = s.history(HistoryEntity.ADR_LINK, created.id() + "|issue:" + issue).getFirst();
        CorrectService corrections = s.bean(CorrectService.class);

        for (HistoryEntry row : List.of(createRow, linkRow)) {
            assertThat(refused(() -> corrections.correct(Scenario.ISSUE_ONLY,
                    new CorrectCommand(Scenario.uuid(), row.id(), Scenario.REASON))))
                    .as("a session without adr_update corrects %s", row.entity())
                    .isEqualTo(TrustCode.SESSION_NOT_GRANTED);
            assertThat(refused(() -> corrections.correct(Scenario.NOGRANT,
                    new CorrectCommand(Scenario.uuid(), row.id(), Scenario.REASON))))
                    .as("a session without any permission in the project is not told that the row exists")
                    .isEqualTo(LookupCode.NOT_FOUND);
        }
        assertThat(s.history(HistoryEntity.ADR, created.id())).extracting(HistoryEntry::op)
                .doesNotContain(HistoryOp.CORRECT);

        String updater = s.actorWith("adr_update");
        for (HistoryEntry row : List.of(createRow, linkRow)) {
            long correction = corrections.correct(updater,
                    new CorrectCommand(Scenario.uuid(), row.id(), Scenario.REASON)).historyId();
            HistoryEntry written = s.history(row.entity(), row.entityId()).getLast();
            assertThat(written.id()).isEqualTo(correction);
            assertThat(written.op()).isEqualTo(HistoryOp.CORRECT);
            assertThat(written.correctsId()).isEqualTo(row.id());
            assertThat(written.projectId()).isEqualTo(s.projectId());
        }
        assertThat(row(s, created.id()).version()).isEqualTo(created.version());

        // in a batch the correction pins the project of the record and needs the same grant
        List<BatchOpInput> batched = List.of(
                new BatchOpInput.Correct(Objects.requireNonNull(createRow.id()), Scenario.REASON, null));
        BatchService batches = s.bean(BatchService.class);
        assertThat(refused(() -> batches.batch(Scenario.ISSUE_ONLY, Scenario.uuid(), batched)))
                .isEqualTo(TrustCode.SESSION_NOT_GRANTED);
        assertThat(batches.batch(updater, Scenario.uuid(), batched).count()).isEqualTo(1);
        assertThat(s.history(HistoryEntity.ADR, created.id()).getLast().correctsId()).isEqualTo(createRow.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8005")
    @Test
    @DisplayName("ADR-50: COMMITTED ADR updates that only change links or only supersede an older ADR return the positive history_id of the first written history row instead of -1")
    void linkOnlyAndSupersedesOnlyUpdatesReturnPositiveHistoryId(Scenario s) {
        AdrResult oldAdr = accepted(s, "Old decision");
        AdrResult current = accepted(s, "Current decision");
        String issue = s.newIssue("linked for history").id();
        s.ensureMilestone("M-HIST");

        // 1. Record link-only update returns the ADR_LINK history row id
        AdrResult linkedIssue = adrs(s).save(Scenario.AUTHOR,
                links(current.id(), current.version(), new LinkInput("issue", issue, null)));
        assertThat(linkedIssue.historyId()).isPositive();
        assertThat(s.historyRow(linkedIssue.historyId()).entity()).isEqualTo(HistoryEntity.ADR_LINK);
        assertThat(s.historyRow(linkedIssue.historyId()).op()).isEqualTo(HistoryOp.LINK);

        // 2. Milestone link-only and unlink-only updates return positive ADR history row ids
        AdrResult linkedMilestone = adrs(s).save(Scenario.AUTHOR,
                links(current.id(), current.version(), new LinkInput("milestone", "M-HIST", null)));
        assertThat(linkedMilestone.historyId()).isPositive();
        assertThat(s.historyRow(linkedMilestone.historyId()).entity()).isEqualTo(HistoryEntity.ADR);
        assertThat(s.historyRow(linkedMilestone.historyId()).op()).isEqualTo(HistoryOp.LINK);

        AdrResult unlinkedMilestone = adrs(s).save(Scenario.AUTHOR,
                links(current.id(), current.version(), new LinkInput("milestone", "M-HIST", true)));
        assertThat(unlinkedMilestone.historyId()).isPositive();
        assertThat(s.historyRow(unlinkedMilestone.historyId()).op()).isEqualTo(HistoryOp.UNLINK);

        // 3. Supersedes-only update on an already-ACCEPTED ADR returns the superseded ADR's TRANSITION history row id
        AdrResult superseded = adrs(s).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), current.id(),
                current.version(), null, null, null, null, null, null, null, null, null, List.of(oldAdr.id()), null,
                null, Scenario.REASON));
        assertThat(superseded.superseded()).containsExactly(oldAdr.id());
        assertThat(superseded.historyId()).isPositive();
        HistoryEntry moved = s.historyRow(superseded.historyId());
        assertThat(moved.entity()).isEqualTo(HistoryEntity.ADR);
        assertThat(moved.entityId()).isEqualTo(oldAdr.id());
        assertThat(moved.op()).isEqualTo(HistoryOp.TRANSITION);
        assertThat(moved.toState()).isEqualTo("SUPERSEDED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8006")
    @Test
    @DisplayName("ADR-51: ADR milestone links accept milestone_id across milestone renames (including synthetic IDs over 100 chars) as well as backward-compatible milestone names")
    void milestoneLinksAcceptMilestoneIdAcrossRename(Scenario s) {
        MilestoneService milestoneService = s.bean(MilestoneService.class);
        milestoneService.add(s.projectId(), "M-OLD-NAME", null);
        String milestoneId = milestoneService.list(s.projectId(), true).stream()
                .filter(m -> "M-OLD-NAME".equals(m.name())).findFirst().orElseThrow().id();
        AdrResult adr = accepted(s, "Milestone ID linking");

        // Rename the milestone, then link and unlink via its stable milestone_id
        milestoneService.update(s.projectId(), s.readMilestone(milestoneId), "M-NEW-NAME", null);
        AdrResult linked = adrs(s).save(Scenario.AUTHOR,
                links(adr.id(), adr.version(), new LinkInput("milestone", milestoneId, null)));
        assertThat(linked.historyId()).isPositive();
        AdrDetail afterLink = s.bean(AdrReadService.class).detail(adr.id());
        assertThat(afterLink.milestones()).extracting(DetailService.MilestoneRef::milestoneId)
                .containsExactly(milestoneId);
        assertThat(afterLink.milestones()).extracting(DetailService.MilestoneRef::name)
                .containsExactly("M-NEW-NAME");

        // Old name is NOT_FOUND, while milestone_id cleanly unlinks
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR,
                links(adr.id(), adr.version(), new LinkInput("milestone", "M-OLD-NAME", true)))))
                .isEqualTo(LookupCode.NOT_FOUND);
        AdrResult unlinked = adrs(s).save(Scenario.AUTHOR,
                links(adr.id(), adr.version(), new LinkInput("milestone", milestoneId, true)));
        assertThat(unlinked.historyId()).isPositive();
        assertThat(s.bean(AdrReadService.class).detail(adr.id()).milestones()).isEmpty();

        // Backward-compatible lookup by current name still works (including surrounding whitespace)
        adrs(s).save(Scenario.AUTHOR, links(adr.id(), adr.version(), new LinkInput("milestone", " M-NEW-NAME ", null)));
        assertThat(s.bean(AdrReadService.class).detail(adr.id()).milestones())
                .extracting(DetailService.MilestoneRef::milestoneId).containsExactly(milestoneId);

        // Long (> 100 chars, <= 200 chars) synthetic milestone_id passes validation (NOT_FOUND if absent, not VALIDATION_FAILED)
        String syntheticId = "msc:" + "a".repeat(120);
        assertThat(refused(() -> adrs(s).save(Scenario.AUTHOR,
                links(adr.id(), adr.version(), new LinkInput("milestone", syntheticId, null)))))
                .isEqualTo(LookupCode.NOT_FOUND);
    }
}
