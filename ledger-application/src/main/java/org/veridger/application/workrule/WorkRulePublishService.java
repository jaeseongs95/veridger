// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.gate.GateSession;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.PublishPreview;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.PublishedRuleVer;
import org.veridger.application.workrule.WorkRulePlanner.ProjectComposition;
import org.veridger.application.workrule.WorkRulePlanner.PublishPlan;
import org.veridger.application.workrule.WorkRulePlanner.RuleEntry;
import org.veridger.application.write.Rows;
import org.veridger.application.write.WriteContext;
import org.veridger.database.repository.WorkRuleMutationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.DraftRow;
import org.veridger.database.repository.WorkRuleReadRepository.HeadRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Reason;
import org.veridger.domain.workrule.WorkRuleSetCode;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * Publishes immutable work-rule revisions and updates affected project heads.
 * Supports both owner publishing (admin web with {@code expected_draft_rev} and CLI without it) and delegated
 * {@code PROJECT}-set publishing ({@code ledger_rules_publish}, where the caller pins the project before invoking
 * this service). Never pins a {@code project} row after acquiring any work-rule lock.
 */
@Service
@Transactional
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class WorkRulePublishService {

    private static final Runnable NO_REAUTH_CHECK = () -> {
    };

    public record DelegatedPublishOutcome(PublishResult result, List<PublishedRuleVer> changedVersions,
            List<String> retiredRuleIds) {
    }

    private final WorkRuleReadRepository read;
    private final WorkRuleMutationRepository mut;
    private final WorkRulePlanner planner;
    private final WorkRuleSetService sets;
    private final OwnerAuditWriter audit;
    private final HistoryWriter history;
    private final Clock clock;

    /**
     * Previews a pending publish for {@code setCode}. Reads {@code work_rule_set.draft_rev} BEFORE reading
     * {@code work_rule_draft} so concurrent draft edits cannot publish unpreviewed content when the returned
     * {@code draftRev} is passed back as {@code expectedDraftRev}.
     */
    @Transactional(readOnly = true)
    public PublishPreview previewPublish(String rawSetCode) {
        WorkRuleSetCode code = WorkRuleSetCode.of(rawSetCode);
        SetRow set = read.findSet(code.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", code.value())));
        List<DraftRow> drafts = read.draftsOfSet(code.value());
        return planner.planPublish(set, drafts, false).preview();
    }

    /**
     * Owner publish for a {@code PROJECT} or {@code SHARED} set. The admin web always passes the {@code expectedDraftRev} of the
     * preview that it showed ({@code VERSION_CONFLICT} on mismatch); {@code ledger-server-tool rules-publish} shows none and passes
     * {@code null}.
     */
    public PublishResult publishAsOwner(String rawSetCode, @Nullable String rawReason, @Nullable Long expectedDraftRev,
            OwnerIdentity actor) {
        return publishAsOwner(rawSetCode, rawReason, expectedDraftRev, actor, NO_REAUTH_CHECK);
    }

    /**
     * Owner publish that runs {@code requireGlobalReauth} after acquiring {@code work_rule_lock -> work_rule_set} when
     * the locked set targets {@code all_projects}, so a concurrent toggle cannot bypass step-up verification. It is the
     * last check before the change: a publication that is refused for its drafts keeps the owner's proof.
     */
    public PublishResult publishAsOwner(String rawSetCode, @Nullable String rawReason, @Nullable Long expectedDraftRev,
            OwnerIdentity actor, Runnable requireGlobalReauth) {
        return publish(rawSetCode, null, rawReason, expectedDraftRev, actor, requireGlobalReauth);
    }

    /**
     * Owner publish of a change or a retirement that is not stored as a draft: every draft of the set stays where it is.
     * {@code requireGlobalReauth} is asked as in {@link #publishAsOwner(String, String, Long, OwnerIdentity, Runnable)}.
     */
    PublishResult publishUnstoredAsOwner(DraftRow draft, String reason, OwnerIdentity actor, Runnable requireGlobalReauth) {
        return publish(draft.setCode(), draft, reason, null, actor, requireGlobalReauth);
    }

    /**
     * Owner publish of the stored draft of one rule alone: the other drafts of the set stay where they are. The caller staged the
     * draft in the same transaction, so there is no preview to compare. {@code requireGlobalReauth} is asked as in
     * {@link #publishAsOwner(String, String, Long, OwnerIdentity, Runnable)}.
     */
    PublishResult publishRuleAsOwner(String setCode, String ruleId, String reason, OwnerIdentity actor,
            Runnable requireGlobalReauth) {
        DraftRow stored = read.findDraft(ruleId).orElseThrow();
        PublishResult result = publish(setCode, stored, reason, null, actor, requireGlobalReauth);
        mut.deleteDraft(ruleId, setCode);
        return result;
    }

    /** Publishes {@code only}, which the caller clears, or when it is null every draft of the set, which this clears. */
    private PublishResult publish(String rawSetCode, @Nullable DraftRow only, @Nullable String rawReason,
            @Nullable Long expectedDraftRev, OwnerIdentity actor, Runnable requireGlobalReauth) {
        Objects.requireNonNull(requireGlobalReauth, "requireGlobalReauth");
        WorkRuleSetCode code = WorkRuleSetCode.of(rawSetCode);
        String reason = Reason.validated(rawReason);
        mut.lockSentinel();
        lockSetForPublish(code.value(), expectedDraftRev);

        SetRow set = read.findSet(code.value()).orElseThrow();
        if (set.state() != WorkRuleSetState.ACTIVE) {
            throw ValidationException.invalid("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, code.value());
        }
        List<DraftRow> drafts = only == null ? read.draftsOfSet(code.value()) : List.of(only);
        PublishPlan plan = planner.planPublish(set, drafts, true);
        if (plan.noChange()) {
            throw new TransitionException(TransitionCode.NO_CHANGE, List.of(code.value()));
        }
        if (set.allProjects()) {
            requireGlobalReauth.run();
        }

        Instant now = clock.instant();
        List<PublishedRuleVer> newVersions = persistSetRevision(plan, actor.value(), reason, false, now);
        if (only == null) {
            mut.deleteAllDraftsOfSet(code.value());
        }
        List<AffectedProjectRev> affected = advanceAllAffectedHeads(plan, false, now);

        audit.record(actor, OwnerAction.RULE_PUBLISH, code.value(),
                "rev=" + plan.nextRevNo() + ", affected=" + affected.size() + ", reason=" + reason);
        if (set.kind() == WorkRuleSetKind.PROJECT) {
            WriteContext ownerCtx = new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN),
                    Reason.of(reason), OperationKey.parse(UUID.randomUUID().toString()));
            appendRuleHistory(ownerCtx, Objects.requireNonNull(set.projectId(), "project_id"), plan.nextRevNo(),
                    newVersions, plan.retiredRuleIds());
        }
        return new PublishResult(code.value(), plan.nextRevNo(), plan.setSha256(), affected, newVersions);
    }

    /**
     * Owner publish of the drafts that the caller read at {@code expectedDraftRev}, which is required. A set of every project is
     * published only when {@code confirm} repeats its code and the session spends one re-authentication; whether it is one is
     * asked of the locked set.
     */
    public PublishResult publishConfirmed(String rawSetCode, @Nullable String rawReason, @Nullable Long expectedDraftRev,
            @Nullable String confirm, StepUpState stepUp, OwnerIdentity actor) {
        WorkRuleSetCode code = WorkRuleSetCode.of(rawSetCode);
        if (expectedDraftRev == null) {
            throw ValidationException.invalid("expectedDraftRev", ValidationReason.REQUIRED);
        }
        return publishAsOwner(rawSetCode, rawReason, expectedDraftRev, actor, () -> {
            WorkRuleSetService.requireConfirmed(code, confirm);
            stepUp.requireAndConsume();
        });
    }

    /**
     * Delegated publish for a {@code PROJECT} set only, invoked by {@code RulesPublishOperation} AFTER it has pinned
     * the project row and completed its lockless pre-check. Acquires {@code work_rule_lock -> work_rule_set
     * (expected_draft_rev) -> project_rules_head}, invokes {@code ackCheckOnLockedHead} with the locked head revision
     * and hash, re-checks no self-authored draft exists, writes the immutable revision with {@code delegated = 1},
     * and returns the result (caller writes {@code history} and stamps its {@code session_grant}).
     */
    public DelegatedPublishOutcome publishDelegatedProjectSet(String projectId, String setCode, long expectedDraftRev,
            String reason, String publisherAuthorId, BiConsumer<Long, @Nullable String> ackCheckOnLockedHead) {
        mut.lockSentinel();
        lockSetForPublish(setCode, expectedDraftRev);

        SetRow set = read.findSet(setCode).orElseThrow();
        if (set.kind() != WorkRuleSetKind.PROJECT || !Objects.equals(projectId, set.projectId())) {
            throw new TrustException(TrustCode.SESSION_NOT_GRANTED,
                    List.of(publisherAuthorId, "rule_publish", projectId));
        }
        if (!mut.lockHead(projectId)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId));
        }
        HeadRow lockedHead = read.findHead(projectId).orElseThrow();
        ackCheckOnLockedHead.accept(lockedHead.revNo(), lockedHead.sha256());

        List<DraftRow> drafts = read.draftsOfSet(setCode);
        for (DraftRow draft : drafts) {
            if (Objects.equals(publisherAuthorId, draft.originAuthor())) {
                throw new TransitionException(TransitionCode.SAME_SESSION, List.of());
            }
        }

        PublishPlan plan = planner.planPublish(set, drafts, true);
        if (plan.noChange()) {
            throw new TransitionException(TransitionCode.NO_CHANGE, List.of(setCode));
        }

        Instant now = clock.instant();
        List<PublishedRuleVer> newVersions = persistSetRevision(plan, publisherAuthorId, reason, true, now);
        mut.deleteAllDraftsOfSet(setCode);
        List<AffectedProjectRev> affected = advanceAllAffectedHeads(plan, true, now);
        PublishResult result = new PublishResult(setCode, plan.nextRevNo(), plan.setSha256(), affected, newVersions);
        return new DelegatedPublishOutcome(result, newVersions, plan.retiredRuleIds());
    }

    /** Appends {@code RULE} history entries for newly versioned and retired rules of a {@code PROJECT} set. */
    public void appendRuleHistory(WriteContext ctx, String projectId, long setRevNo,
            List<PublishedRuleVer> newVersions, List<String> retiredRuleIds) {
        for (PublishedRuleVer ver : newVersions) {
            ChangeSet changes = ChangeSet.empty()
                    .with("ver_no", null, Long.toString(ver.verNo()))
                    .with("set_rev_no", null, Long.toString(setRevNo));
            history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.RULE, ver.ruleId(),
                    ver.verNo() == 1 ? HistoryOp.CREATE : HistoryOp.EDIT, changes).withProject(projectId));
        }
        for (String retiredId : retiredRuleIds) {
            ChangeSet changes = ChangeSet.empty()
                    .with("state", WorkRuleSetState.ACTIVE.name(), WorkRuleSetState.RETIRED.name())
                    .with("set_rev_no", null, Long.toString(setRevNo));
            history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.RULE, retiredId,
                    HistoryOp.TRANSITION, changes)
                    .withStates(WorkRuleSetState.ACTIVE.name(), WorkRuleSetState.RETIRED.name())
                    .withProject(projectId));
        }
    }

    /**
     * Locks the set for a publication. It clears the drafts, so {@code draft_rev} counts it as it counts a draft write: a page or a
     * session that read the drafts before the publication is out of date after it.
     */
    private void lockSetForPublish(String setCode, @Nullable Long expectedDraftRev) {
        if (expectedDraftRev == null) {
            if (!mut.lockSetForDraft(setCode)) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", setCode));
            }
            return;
        }
        if (!mut.lockSetExpectingDraftRev(setCode, expectedDraftRev)) {
            Optional<SetRow> current = read.findSet(setCode);
            if (current.isEmpty()) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", setCode));
            }
            throw Rows.versionConflict("work_rule_set", setCode, expectedDraftRev, current.orElseThrow().draftRev());
        }
    }

    private List<PublishedRuleVer> persistSetRevision(PublishPlan plan, String publishedBy, String reason,
            boolean delegated, Instant now) {
        String setCode = plan.set().setCode();
        List<PublishedRuleVer> newVersions = new ArrayList<>();

        // 1. Insert new work_rule rows first so FK references from work_rule_ver (including overrides) succeed
        for (RuleEntry rule : plan.activeRules()) {
            if (rule.insertRuleRow()) {
                mut.insertRule(rule.ruleId(), setCode, rule.verNo(), WorkRuleSetState.ACTIVE);
            }
        }
        // 2. Insert immutable work_rule_ver (+ phases) and advance work_rule pointers
        for (RuleEntry rule : plan.activeRules()) {
            if (rule.newVersion()) {
                mut.insertRuleVer(new RuleVerRow(rule.ruleId(), setCode, rule.verNo(), rule.level(), rule.role(),
                        rule.kindCode(), rule.adrRef(), rule.sourceQuote(), rule.overridesRuleId(), rule.sortOrder(),
                        rule.phases(), rule.title(), rule.body(), publishedBy, now));
                if (!rule.insertRuleRow()) {
                    mut.updateRulePointer(rule.ruleId(), rule.verNo(), WorkRuleSetState.ACTIVE);
                }
                newVersions.add(new PublishedRuleVer(rule.ruleId(), rule.verNo()));
            }
        }
        // 3. Mark retired rules RETIRED on work_rule pointer table
        for (String retiredId : plan.retiredRuleIds()) {
            long lastVer = read.findRule(retiredId).orElseThrow().verNo();
            mut.updateRulePointer(retiredId, lastVer, WorkRuleSetState.RETIRED);
        }
        // 4. Insert immutable work_rule_rev and work_rule_rev_item
        mut.insertSetRev(setCode, plan.nextRevNo(), plan.setSha256(), publishedBy, now, reason, delegated);
        for (RuleEntry rule : plan.activeRules()) {
            mut.insertSetRevItem(setCode, plan.nextRevNo(), rule.ruleId(), rule.verNo());
        }
        return List.copyOf(newVersions);
    }

    private List<AffectedProjectRev> advanceAllAffectedHeads(PublishPlan plan, boolean headAlreadyLocked, Instant now) {
        List<AffectedProjectRev> affected = new ArrayList<>(plan.compositions().size());
        for (ProjectComposition comp : plan.compositions()) {
            if (!headAlreadyLocked) {
                mut.lockHead(comp.projectId());
            }
            affected.add(sets.advanceHead(comp.projectId(), comp, now));
        }
        return List.copyOf(affected);
    }
}
