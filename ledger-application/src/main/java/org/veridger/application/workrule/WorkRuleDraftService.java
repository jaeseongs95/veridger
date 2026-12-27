// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.gate.GateSession;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.ImportedDrafts;
import org.veridger.application.workrule.WorkRuleModels.RevertResult;
import org.veridger.application.write.Rows;
import org.veridger.application.write.WriteContext;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.WorkRuleMutationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.DraftRow;
import org.veridger.database.repository.WorkRuleReadRepository.ProposalRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRevRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.veridger.domain.workrule.RuleProposalDecision;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleId;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRuleMarkdown;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetCode;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.domain.workrule.WorkRuleText;

/**
 * Owner-only draft editing, historical revision revert, Markdown import, and proposal decision service.
 * Every draft mutation acquires the owning {@code work_rule_set} lock ({@code draft_rev + 1}) before writing
 * {@code work_rule_draft}, and never pins a {@code project} row afterward.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class WorkRuleDraftService {

    /** The largest Markdown document that an import reads, in bytes of UTF-8 (256 KiB). */
    public static final int MAX_IMPORT_BYTES = 256 * 1024;

    private static final String DEFAULT_IMPORT_KIND = "PROCESS";

    private final WorkRuleReadRepository read;
    private final WorkRuleMutationRepository mut;
    private final CommonCodeRepository codes;
    private final AdrRepository adrs;
    private final OwnerAuditWriter audit;
    private final HistoryWriter history;
    private final Clock clock;

    /**
     * Creates or updates an owner draft row ({@code origin_author = NULL}) under the set lock. {@code expectedDraftRev} is the
     * draft revision that the owner saw: a draft staged or edited since then is not replaced unseen ({@code VERSION_CONFLICT}).
     */
    public DraftItemView saveDraftAsOwner(String rawSetCode, @Nullable DraftInput input, long expectedDraftRev,
            OwnerIdentity actor) {
        WorkRuleSetCode setCode = WorkRuleSetCode.of(rawSetCode);
        if (input == null || input.action() == null) {
            throw ValidationException.invalid("action", ValidationReason.REQUIRED);
        }
        SetRow set = active(lockedAtDraftRev(setCode, expectedDraftRev));
        DraftRow saved = switch (input.action()) {
            case ADD -> saveAddDraft(set, input);
            case CHANGE -> saveChangeDraft(set, input);
            case RETIRE -> saveRetireDraft(set, input);
        };
        audit.record(actor, OwnerAction.RULE_SET_EDIT, setCode.value(),
                "action=draft_" + input.action().name().toLowerCase(Locale.ROOT) + ", rule_id=" + saved.ruleId());
        return WorkRulePlanner.toDraftView(saved);
    }

    /**
     * The draft that {@link #saveDraftAsOwner} would make of a change or the retirement of a published rule, checked and audited as
     * a saved one is, and not stored: a draft of the rule that waits stays as it is.
     */
    DraftRow unstoredDraftAsOwner(String rawSetCode, DraftInput input, long expectedDraftRev, OwnerIdentity actor) {
        WorkRuleSetCode setCode = WorkRuleSetCode.of(rawSetCode);
        SetRow set = active(lockedAtDraftRev(setCode, expectedDraftRev));
        DraftRow draft = input.action() == WorkRuleDraftAction.RETIRE ? retireDraft(set, input) : changeDraft(set, input);
        audit.record(actor, OwnerAction.RULE_SET_EDIT, setCode.value(),
                "action=draft_" + input.action().name().toLowerCase(Locale.ROOT) + ", rule_id=" + draft.ruleId());
        return draft;
    }

    /**
     * Deletes a staged draft row from {@code setCode}, bumping {@code draft_rev}. {@code expectedDraftRev} is the draft revision
     * that the owner saw: a draft edited since then is not deleted unseen ({@code VERSION_CONFLICT}).
     */
    public void deleteDraftAsOwner(String rawSetCode, String rawRuleId, long expectedDraftRev, OwnerIdentity actor) {
        WorkRuleSetCode setCode = WorkRuleSetCode.of(rawSetCode);
        WorkRuleId ruleId = WorkRuleId.of(rawRuleId);
        lockedAtDraftRev(setCode, expectedDraftRev);
        if (!mut.deleteDraft(ruleId.value(), setCode.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_draft", ruleId.value()));
        }
        audit.record(actor, OwnerAction.RULE_SET_EDIT, setCode.value(),
                "action=draft_delete, rule_id=" + ruleId.value());
    }

    /**
     * Replaces all drafts of {@code setCode} so that publishing them restores the exact rule set of {@code targetRevNo}.
     * Deletes every existing draft (including pending ADDs) while preserving pending proposals. {@code expectedDraftRev} is the
     * draft revision that the owner saw: a draft staged since then is not deleted unseen ({@code VERSION_CONFLICT}).
     */
    public RevertResult revertDraftsToRevAsOwner(String rawSetCode, long targetRevNo, long expectedDraftRev,
            OwnerIdentity actor) {
        WorkRuleSetCode setCode = WorkRuleSetCode.of(rawSetCode);
        if (targetRevNo < 1) {
            throw ValidationException.invalid("rev_no", ValidationReason.OUT_OF_RANGE, "1", "MAX");
        }
        lockedAtDraftRev(setCode, expectedDraftRev);
        if (read.findSetRev(setCode.value(), targetRevNo).isEmpty()) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_rev", setCode.value() + "@" + targetRevNo));
        }
        List<RuleVerRow> targetRules = read.rulesOfSetRev(setCode.value(), targetRevNo);
        Optional<SetRevRow> latestRev = read.latestSetRev(setCode.value());
        List<RuleVerRow> currentActive = latestRev.map(r -> read.rulesOfSetRev(setCode.value(), r.revNo()))
                .orElse(List.of());

        int deleted = mut.deleteAllDraftsOfSet(setCode.value());
        Set<String> targetIds = new HashSet<>();
        int created = 0;
        for (RuleVerRow r : targetRules) {
            targetIds.add(r.ruleId());
            mut.insertDraft(r.ruleId(), setCode.value(), WorkRuleDraftAction.CHANGE, r.level(), r.role(),
                    r.kindCode(), r.adrRef(), r.sourceQuote(), r.overridesRuleId(), r.sortOrder(), r.title(), r.body(),
                    r.phases(), null, null);
            created++;
        }
        for (RuleVerRow cur : currentActive) {
            if (!targetIds.contains(cur.ruleId())) {
                mut.insertDraft(cur.ruleId(), setCode.value(), WorkRuleDraftAction.RETIRE, cur.level(),
                        cur.role(), cur.kindCode(), cur.adrRef(), cur.sourceQuote(), cur.overridesRuleId(),
                        cur.sortOrder(), cur.title(), cur.body(), cur.phases(), null, null);
                created++;
            }
        }
        SetRow updated = read.findSet(setCode.value()).orElseThrow();
        audit.record(actor, OwnerAction.RULE_SET_EDIT, setCode.value(),
                "action=revert_drafts, target_rev=" + targetRevNo + ", deleted=" + deleted + ", created=" + created);
        return new RevertResult(setCode.value(), targetRevNo, updated.draftRev(), deleted, created);
    }

    /**
     * Imports a Markdown document as {@code ADD} drafts without a look at the drafts that are there, or answers with
     * {@code dryRun} what it would make ({@code rules-import}): see {@link #previewImport} and {@link #importMarkdown}.
     */
    public List<DraftItemView> importMarkdownAsOwner(String rawSetCode, @Nullable String markdownContent,
            boolean dryRun, OwnerIdentity actor) {
        WorkRuleSetCode setCode = WorkRuleSetCode.of(rawSetCode);
        String text = importText(markdownContent);
        return dryRun ? preview(setCode, text).items() : stage(lockedForDraft(setCode), text, actor).items();
    }

    /**
     * The {@code ADD} drafts that {@link #importMarkdown} would make now. The set is read before its drafts, so the answered
     * {@code draftRev}, sent back as {@code expectedDraftRev}, does not hide a draft that the preview missed.
     */
    @Transactional(readOnly = true)
    public ImportedDrafts previewImport(String rawSetCode, @Nullable String markdownContent) {
        return preview(WorkRuleSetCode.of(rawSetCode), importText(markdownContent));
    }

    /**
     * Makes {@code ADD} drafts of an untrusted Markdown document and publishes nothing. An exported rule document
     * ({@link WorkRuleMarkdown#hasHeader}) gives each of its rules back with all of its fields, in the order of the document and
     * with new numbers in this set. In any other document each list item is a rule: the heading above it names its
     * {@code WORK_RULE_KIND}, and its level is MUST for MUST or 반드시, else SHOULD.
     *
     * @param expectedDraftRev the draft revision that the owner saw, required ({@code VERSION_CONFLICT} when it is another now)
     */
    public ImportedDrafts importMarkdown(String rawSetCode, @Nullable String markdownContent,
            @Nullable Long expectedDraftRev, OwnerIdentity actor) {
        WorkRuleSetCode setCode = WorkRuleSetCode.of(rawSetCode);
        String text = importText(markdownContent);
        if (expectedDraftRev == null) {
            throw ValidationException.invalid("expectedDraftRev", ValidationReason.REQUIRED);
        }
        return stage(lockedAtDraftRev(setCode, expectedDraftRev), text, actor);
    }

    private static String importText(@Nullable String markdownContent) {
        if (markdownContent == null) {
            throw ValidationException.invalid("content", ValidationReason.REQUIRED);
        }
        if (markdownContent.getBytes(StandardCharsets.UTF_8).length > MAX_IMPORT_BYTES) {
            throw ValidationException.invalid("content", ValidationReason.WORK_RULES_IMPORT_TOO_LARGE,
                    Integer.toString(MAX_IMPORT_BYTES));
        }
        return VisibleText.normalize(markdownContent, true);
    }

    private ImportedDrafts preview(WorkRuleSetCode setCode, String text) {
        SetRow set = read.findSet(setCode.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", setCode.value())));
        int order = nextSortOrder(setCode.value());
        long seq = set.nextRuleNo();
        List<DraftItemView> items = new ArrayList<>();
        for (ValidatedFields rule : importedRules(set, text)) {
            seq++;
            items.add(new DraftItemView(WorkRuleId.of(setCode, seq).value(), setCode.value(), WorkRuleDraftAction.ADD,
                    rule.level(), rule.phases(), rule.role(), rule.kindCode(), rule.adrRef(), rule.sourceQuote(),
                    rule.overridesRuleId(), order, rule.title(), rule.body(), null, null, 0L));
            order += 10;
        }
        return new ImportedDrafts(setCode.value(), set.draftRev(), items);
    }

    /** Stages the rules of the document in the set, which the caller locked for a change of its drafts. */
    private ImportedDrafts stage(SetRow locked, String text, OwnerIdentity actor) {
        SetRow set = active(locked);
        WorkRuleSetCode setCode = WorkRuleSetCode.of(set.setCode());
        int order = nextSortOrder(setCode.value());
        List<DraftItemView> created = new ArrayList<>();
        for (ValidatedFields rule : importedRules(set, text)) {
            String ruleId = WorkRuleId.of(setCode, mut.nextRuleNo(setCode.value())).value();
            mut.insertDraft(ruleId, setCode.value(), WorkRuleDraftAction.ADD, rule.level(), rule.role(), rule.kindCode(),
                    rule.adrRef(), rule.sourceQuote(), rule.overridesRuleId(), order, rule.title(), rule.body(),
                    rule.phases(), null, null);
            created.add(WorkRulePlanner.toDraftView(read.findDraft(ruleId).orElseThrow()));
            order += 10;
        }
        audit.record(actor, OwnerAction.RULE_SET_EDIT, setCode.value(), "action=import, count=" + created.size());
        return new ImportedDrafts(setCode.value(), set.draftRev(), created);
    }

    /** The rules of the document, checked as the fields of a draft that the owner types in are. */
    private List<ValidatedFields> importedRules(SetRow set, String text) {
        if (!WorkRuleMarkdown.hasHeader(text.getBytes(StandardCharsets.UTF_8))) {
            return parseMarkdownItems(text, codes.catalog(CodeGroup.WORK_RULE_KIND));
        }
        return WorkRuleMarkdown.read(text).stream()
                .map(rule -> validateFields(set, new DraftInput(null, WorkRuleDraftAction.ADD, rule.level().name(),
                        rule.phases().stream().map(WorkRulePhase::name).toList(), rule.role().name(), rule.kindCode(),
                        rule.adrRef(), rule.sourceQuote(), rule.overridesRuleId(), null, rule.title(), rule.body()), null))
                .toList();
    }

    /**
     * Owner decision (ACCEPT/REJECT) on a pending proposal to the rule set {@code setCode}; a proposal to another set is not
     * found there ({@code NOT_FOUND}). Re-verifies target rule set membership under the set lock
     * and stages the proposal as a draft on ACCEPT, recording {@code origin_author = proposedBy}. A rule that has a draft
     * already keeps it, and the proposal stays pending ({@code DRAFT_EXISTS}). {@code expectedDraftRev} is the draft revision that
     * the owner saw: an ACCEPT is refused when the drafts changed since ({@code VERSION_CONFLICT}); a REJECT changes no draft and
     * does not compare it.
     */
    public long decideProposalAsOwner(String setCode, String proposalId, boolean accept, @Nullable String rawReason,
            long expectedVersion, long expectedDraftRev, OwnerIdentity actor) {
        String reason = accept
                ? (VisibleText.text("reason", rawReason, true, true) == null ? "Proposal accepted by owner"
                        : Reason.validated(rawReason))
                : Reason.validated(rawReason);
        ProposalRow initial = read.findProposal(proposalId).filter(found -> Objects.equals(found.setCode(), setCode))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_proposal", proposalId)));
        if (accept) {
            lockedAtDraftRev(WorkRuleSetCode.of(initial.setCode()), expectedDraftRev);
        } else if (!mut.lockSet(initial.setCode())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", initial.setCode()));
        }
        ProposalRow proposal = read.findProposal(proposalId).orElseThrow();
        if (proposal.state() != WorkRuleProposalState.PENDING || proposal.version() != expectedVersion) {
            throw Rows.versionConflict("work_rule_proposal", proposalId, expectedVersion, proposal.version());
        }
        SetRow set = read.findSet(proposal.setCode()).orElseThrow();
        if (proposal.action() != WorkRuleDraftAction.ADD) {
            String targetRuleId = proposal.targetRuleId();
            if (targetRuleId == null) {
                throw ValidationException.invalid("target_rule_id", ValidationReason.WORK_RULE_WRONG_SET, "null");
            }
            RuleRow targetRule = read.findRule(targetRuleId)
                    .orElseThrow(() -> ValidationException.invalid("target_rule_id",
                            ValidationReason.WORK_RULE_WRONG_SET, targetRuleId));
            if (!Objects.equals(targetRule.setCode(), proposal.setCode())) {
                throw ValidationException.invalid("target_rule_id", ValidationReason.WORK_RULE_WRONG_SET,
                        targetRuleId);
            }
        }
        Instant now = clock.instant();
        if (!mut.decideProposal(proposalId, accept ? WorkRuleProposalState.ACCEPTED : WorkRuleProposalState.REJECTED,
                actor.value(), now, reason, expectedVersion)) {
            throw Rows.versionConflict("work_rule_proposal", proposalId, expectedVersion, -1L);
        }
        if (accept) {
            applyAcceptedProposalToDraft(set.setCode(), proposal.proposalId());
        }
        RuleProposalDecision decision = accept ? RuleProposalDecision.ACCEPT : RuleProposalDecision.REJECT;
        audit.record(actor, OwnerAction.RULE_PROPOSAL_DECIDE, proposalId,
                "decision=" + decision.token() + ", set=" + proposal.setCode());
        if (set.kind() == WorkRuleSetKind.PROJECT) {
            WriteContext ownerCtx = new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN),
                    Reason.of(reason), OperationKey.parse(UUID.randomUUID().toString()));
            String nextState = accept ? WorkRuleProposalState.ACCEPTED.name() : WorkRuleProposalState.REJECTED.name();
            ChangeSet changes = ChangeSet.empty()
                    .with("state", WorkRuleProposalState.PENDING.name(), nextState)
                    .with("decided_by", null, actor.value());
            history.append(ownerCtx, HistoryWriter.Entry.of(HistoryEntity.RULE_PROPOSAL, proposalId,
                    HistoryOp.TRANSITION, changes)
                    .withStates(WorkRuleProposalState.PENDING.name(), nextState)
                    .withProject(Objects.requireNonNull(set.projectId(), "project_id")));
        }
        return read.findSet(proposal.setCode()).orElseThrow().draftRev();
    }

    /**
     * Stages an accepted proposal as a draft, for both owner decisions and delegated {@code ledger_rule_decide}.
     * Caller MUST already hold the {@code work_rule_set} lock with {@code draft_rev} bumped.
     *
     * @throws ConflictException DRAFT_EXISTS (args: the rule) when the rule of the proposal has a draft already, which the
     *         proposal would replace
     */
    public void applyAcceptedProposalToDraft(String setCode, String proposalId) {
        SetRow set = read.findSet(setCode)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", setCode)));
        ProposalRow proposal = read.findProposal(proposalId)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_proposal", proposalId)));
        switch (proposal.action()) {
            case ADD -> {
                long seq = mut.nextRuleNo(set.setCode());
                String ruleId = WorkRuleId.of(WorkRuleSetCode.of(set.setCode()), seq).value();
                int order = nextSortOrder(set.setCode());
                mut.insertDraft(ruleId, set.setCode(), WorkRuleDraftAction.ADD,
                        Objects.requireNonNull(proposal.level(), "level"),
                        Objects.requireNonNull(proposal.role(), "role"),
                        Objects.requireNonNull(proposal.kindCode(), "kind_code"),
                        proposal.adrRef(), proposal.sourceQuote(), proposal.overridesRuleId(), order,
                        Objects.requireNonNull(proposal.title(), "title"),
                        Objects.requireNonNull(proposal.body(), "body"),
                        Objects.requireNonNull(proposal.phases(), "phases"),
                        proposal.proposedBy(), proposal.proposalId());
            }
            case CHANGE -> {
                RuleVerRow latest = targetWithoutDraft(proposal);
                mut.insertDraft(latest.ruleId(), set.setCode(), WorkRuleDraftAction.CHANGE,
                        Objects.requireNonNull(proposal.level(), "level"),
                        Objects.requireNonNull(proposal.role(), "role"),
                        Objects.requireNonNull(proposal.kindCode(), "kind_code"),
                        proposal.adrRef(), proposal.sourceQuote(), proposal.overridesRuleId(), latest.sortOrder(),
                        Objects.requireNonNull(proposal.title(), "title"),
                        Objects.requireNonNull(proposal.body(), "body"),
                        Objects.requireNonNull(proposal.phases(), "phases"),
                        proposal.proposedBy(), proposal.proposalId());
            }
            case RETIRE -> {
                RuleVerRow latest = targetWithoutDraft(proposal);
                mut.insertDraft(latest.ruleId(), set.setCode(), WorkRuleDraftAction.RETIRE, latest.level(),
                        latest.role(), latest.kindCode(), latest.adrRef(), latest.sourceQuote(),
                        latest.overridesRuleId(), latest.sortOrder(), latest.title(), latest.body(), latest.phases(),
                        proposal.proposedBy(), proposal.proposalId());
            }
        }
    }

    /** The published rule that the proposal changes or retires; refused while that rule has a draft. */
    private RuleVerRow targetWithoutDraft(ProposalRow proposal) {
        String ruleId = proposal.targetRuleId();
        if (ruleId == null) {
            throw ValidationException.invalid("target_rule_id", ValidationReason.WORK_RULE_WRONG_SET, "null");
        }
        RuleVerRow latest = read.findLatestRuleVer(ruleId).orElseThrow(() -> ValidationException.invalid("target_rule_id",
                ValidationReason.WORK_RULE_WRONG_SET, ruleId));
        requireNoDraft(ruleId);
        return latest;
    }

    private void requireNoDraft(String ruleId) {
        if (read.findDraft(ruleId).isPresent()) {
            throw new ConflictException(ConflictCode.DRAFT_EXISTS, List.of(ruleId));
        }
    }

    /** Validates {@code adrRef} against stored ADRs (project-scoped for PROJECT sets, any project for SHARED sets). */
    public @Nullable String validateAdrRef(String setCode, @Nullable String rawAdrRef) {
        SetRow set = read.findSet(setCode)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", setCode)));
        return validateAdrRefRow(set, rawAdrRef);
    }

    private @Nullable String validateAdrRefRow(SetRow set, @Nullable String rawAdrRef) {
        String normalized = WorkRuleText.optionalAdrRef(rawAdrRef);
        if (normalized == null) {
            return null;
        }
        AdrId adrId = AdrId.parse(normalized).orElseThrow(
                () -> ValidationException.invalid("adr_ref", ValidationReason.WORK_RULE_ADR_INVALID, normalized));
        Adr adr = adrs.findById(adrId).orElseThrow(
                () -> ValidationException.invalid("adr_ref", ValidationReason.WORK_RULE_ADR_INVALID, normalized));
        if (set.kind() == WorkRuleSetKind.PROJECT && !Objects.equals(set.projectId(), adr.projectId().value())) {
            throw ValidationException.invalid("adr_ref", ValidationReason.WORK_RULE_ADR_INVALID, normalized);
        }
        return normalized;
    }

    private DraftRow saveAddDraft(SetRow set, DraftInput input) {
        ValidatedFields f = validateFields(set, input, null);
        int sortOrder = input.sortOrder() != null ? input.sortOrder() : nextSortOrder(set.setCode());
        if (VisibleText.isBlank("rule_id", input.ruleId())) {
            long seq = mut.nextRuleNo(set.setCode());
            String ruleId = WorkRuleId.of(WorkRuleSetCode.of(set.setCode()), seq).value();
            mut.insertDraft(ruleId, set.setCode(), WorkRuleDraftAction.ADD, f.level(), f.role(), f.kindCode(),
                    f.adrRef(), f.sourceQuote(), f.overridesRuleId(), sortOrder, f.title(), f.body(), f.phases(), null,
                    null);
            return read.findDraft(ruleId).orElseThrow();
        }
        WorkRuleId ruleId = WorkRuleId.of(input.ruleId());
        DraftRow existing = read.findDraft(ruleId.value())
                .filter(d -> Objects.equals(d.setCode(), set.setCode()) && d.action() == WorkRuleDraftAction.ADD)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_draft", ruleId.value())));
        mut.updateDraft(existing.ruleId(), set.setCode(), WorkRuleDraftAction.ADD, f.level(), f.role(), f.kindCode(),
                f.adrRef(), f.sourceQuote(), f.overridesRuleId(),
                input.sortOrder() != null ? input.sortOrder() : existing.sortOrder(),
                f.title(), f.body(), f.phases(), null, null);
        return read.findDraft(existing.ruleId()).orElseThrow();
    }

    private DraftRow saveChangeDraft(SetRow set, DraftInput input) {
        return stored(changeDraft(set, input));
    }

    private DraftRow saveRetireDraft(SetRow set, DraftInput input) {
        return stored(retireDraft(set, input));
    }

    /** The draft of the owner that changes the published rule that the input names, not stored yet. */
    private DraftRow changeDraft(SetRow set, DraftInput input) {
        RuleVerRow latest = latestOfRule(set, input);
        String ruleId = latest.ruleId();
        ValidatedFields f = validateFields(set, input, ruleId);
        int sortOrder = input.sortOrder() != null ? input.sortOrder() : latest.sortOrder();
        return new DraftRow(ruleId, set.setCode(), ruleId, WorkRuleDraftAction.CHANGE, f.level(), f.role(), f.kindCode(),
                f.adrRef(), f.sourceQuote(), f.overridesRuleId(), sortOrder, f.title(), f.body(), f.phases(), null, null, 0L);
    }

    /** The draft of the owner that retires the published rule that the input names, not stored yet. */
    private DraftRow retireDraft(SetRow set, DraftInput input) {
        RuleVerRow latest = latestOfRule(set, input);
        String ruleId = latest.ruleId();
        return new DraftRow(ruleId, set.setCode(), ruleId, WorkRuleDraftAction.RETIRE, latest.level(), latest.role(),
                latest.kindCode(), latest.adrRef(), latest.sourceQuote(), latest.overridesRuleId(), latest.sortOrder(),
                latest.title(), latest.body(), latest.phases(), null, null, 0L);
    }

    /** Writes the draft of the owner, who saw the one that it replaces when there is one, and answers it as stored. */
    private DraftRow stored(DraftRow draft) {
        upsertDraft(draft.ruleId(), draft.setCode(), draft.action(), draft.level(), draft.role(), draft.kindCode(),
                draft.adrRef(), draft.sourceQuote(), draft.overridesRuleId(), draft.sortOrder(), draft.title(), draft.body(),
                draft.phases());
        return read.findDraft(draft.ruleId()).orElseThrow();
    }

    /** The current version of the published rule that the input names, which has to be a rule of the set. */
    private RuleVerRow latestOfRule(SetRow set, DraftInput input) {
        WorkRuleId ruleId = WorkRuleId.of(input.ruleId());
        RuleRow rule = read.findRule(ruleId.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule", ruleId.value())));
        if (!Objects.equals(rule.setCode(), set.setCode())) {
            throw ValidationException.invalid("rule_id", ValidationReason.WORK_RULE_WRONG_SET, ruleId.value());
        }
        return read.findRuleVer(ruleId.value(), rule.verNo()).orElseThrow();
    }

    /** Locks the set for a change of its drafts, which its {@code draft_rev} counts from here on, and answers it. */
    private SetRow lockedForDraft(WorkRuleSetCode setCode) {
        if (!mut.lockSetForDraft(setCode.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", setCode.value()));
        }
        return read.findSet(setCode.value()).orElseThrow();
    }

    /** {@link #lockedForDraft} for an owner who saw the drafts at {@code expectedDraftRev}, which they still have to be at. */
    private SetRow lockedAtDraftRev(WorkRuleSetCode setCode, long expectedDraftRev) {
        SetRow set = lockedForDraft(setCode);
        // the lock has counted this change already
        long draftRev = set.draftRev() - 1;
        if (draftRev != expectedDraftRev) {
            throw Rows.versionConflict("work_rule_set", setCode.value(), expectedDraftRev, draftRev);
        }
        return set;
    }

    /** The set, which a new draft needs active: a retired set takes none. */
    private static SetRow active(SetRow set) {
        if (set.state() != WorkRuleSetState.ACTIVE) {
            throw ValidationException.invalid("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, set.setCode());
        }
        return set;
    }

    /** Writes the draft of the owner, who saw the one that it replaces when there is one. */
    private void upsertDraft(String ruleId, String setCode, WorkRuleDraftAction action, WorkRuleLevel level,
            WorkRuleRole role, String kindCode, @Nullable String adrRef, @Nullable String sourceQuote,
            @Nullable String overridesRuleId, int sortOrder, String title, String body, List<WorkRulePhase> phases) {
        if (read.findDraft(ruleId).isPresent()) {
            mut.updateDraft(ruleId, setCode, action, level, role, kindCode, adrRef, sourceQuote, overridesRuleId,
                    sortOrder, title, body, phases, null, null);
        } else {
            mut.insertDraft(ruleId, setCode, action, level, role, kindCode, adrRef, sourceQuote, overridesRuleId,
                    sortOrder, title, body, phases, null, null);
        }
    }

    private record ValidatedFields(WorkRuleLevel level, List<WorkRulePhase> phases, WorkRuleRole role, String kindCode,
            @Nullable String adrRef, @Nullable String sourceQuote, @Nullable String overridesRuleId, String title,
            String body) {
    }

    private ValidatedFields validateFields(SetRow set, DraftInput input, @Nullable String selfRuleId) {
        WorkRuleLevel level = Tokens.parse("level", input.level(), WorkRuleLevel.values());
        List<WorkRulePhase> phases = WorkRulePhase.parseRequired(input.phases());
        WorkRuleRole role = Tokens.parse("role", input.role(), WorkRuleRole.values());
        CodeValue kind = CodeValue.of(input.kindCode());
        codes.catalog(CodeGroup.WORK_RULE_KIND).check("kind_code", kind, null);
        String adrRef = validateAdrRefRow(set, input.adrRef());
        String sourceQuote = WorkRuleText.optionalSourceQuote(input.sourceQuote());
        String overridesRuleId = VisibleText.text("overrides_rule_id", input.overridesRuleId(), false, true);
        if (overridesRuleId != null) {
            overridesRuleId = WorkRuleId.of(overridesRuleId).value();
            if (Objects.equals(selfRuleId, overridesRuleId)) {
                throw ValidationException.invalid("overrides_rule_id", ValidationReason.WORK_RULE_OVERRIDE_INVALID,
                        overridesRuleId);
            }
        }
        String title = WorkRuleText.requiredTitle(input.title());
        String body = WorkRuleText.requiredBody(input.body());
        return new ValidatedFields(level, phases, role, kind.value(), adrRef, sourceQuote, overridesRuleId, title,
                body);
    }

    private int nextSortOrder(String setCode) {
        int max = 0;
        Optional<SetRevRow> latest = read.latestSetRev(setCode);
        if (latest.isPresent()) {
            for (RuleVerRow r : read.rulesOfSetRev(setCode, latest.orElseThrow().revNo())) {
                max = Math.max(max, r.sortOrder());
            }
        }
        for (DraftRow d : read.draftsOfSet(setCode)) {
            max = Math.max(max, d.sortOrder());
        }
        return max + 10;
    }

    private static List<ValidatedFields> parseMarkdownItems(String text, CodeCatalog kindCatalog) {
        String currentKind = resolveDefaultKind(kindCatalog);
        List<ValidatedFields> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            String heading = parseHeading(VisibleText.stripEdges(line));
            if (heading != null) {
                currentKind = matchKindFromHeading(heading, kindCatalog, currentKind);
                continue;
            }
            String rawItem = parseListItem(line);
            if (rawItem != null) {
                WorkRuleLevel level = detectLevel(rawItem);
                String body = trimCodePoints(rawItem, WorkRuleText.MAX_BODY);
                String title = trimCodePoints(rawItem, WorkRuleText.MAX_TITLE);
                out.add(new ValidatedFields(level, List.of(WorkRulePhase.GENERAL), WorkRuleRole.ALL, currentKind, null,
                        null, null, WorkRuleText.requiredTitle(title), WorkRuleText.requiredBody(body)));
            }
        }
        return out;
    }

    private static @Nullable String parseHeading(String trimmed) {
        int len = trimmed.length();
        int i = 0;
        while (i < len && trimmed.charAt(i) == '#') {
            i++;
        }
        if (i == 0) {
            return null;
        }
        int wsStart = i;
        while (i < len && VisibleText.isInvisibleEdge(trimmed.charAt(i))) {
            i++;
        }
        if (i == wsStart) {
            return null;
        }
        return trimmed.substring(i);
    }

    /** The text of a list item, or null for a line that is none or has no text; a control character in the text is refused. */
    private static @Nullable String parseListItem(String line) {
        int len = line.length();
        int i = 0;
        while (i < len && VisibleText.isInvisibleEdge(line.charAt(i))) {
            i++;
        }
        if (i == len) {
            return null;
        }
        char marker = line.charAt(i);
        if (marker == '-' || marker == '*') {
            i++;
        } else if (marker >= '0' && marker <= '9') {
            while (i < len && line.charAt(i) >= '0' && line.charAt(i) <= '9') {
                i++;
            }
            if (i == len || line.charAt(i) != '.') {
                return null;
            }
            i++;
        } else {
            return null;
        }
        if (i == len || !VisibleText.isInvisibleEdge(line.charAt(i))) {
            return null;
        }
        return VisibleText.text("content", line.substring(i), true, true);
    }

    private static String trimCodePoints(String text, int max) {
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max));
    }

    private static String resolveDefaultKind(CodeCatalog catalog) {
        for (CommonCode entry : catalog.entries()) {
            if (Objects.equals(DEFAULT_IMPORT_KIND, entry.code().value())) {
                return entry.code().value();
            }
        }
        return catalog.entries().isEmpty() ? DEFAULT_IMPORT_KIND : catalog.entries().getFirst().code().value();
    }

    private static String matchKindFromHeading(String heading, CodeCatalog catalog, String fallback) {
        String lower = heading.toLowerCase(Locale.ROOT);
        for (CommonCode entry : catalog.entries()) {
            String codeLower = entry.code().value().toLowerCase(Locale.ROOT);
            String enLower = entry.nameEn().toLowerCase(Locale.ROOT);
            String ko = entry.nameKo();
            if (lower.contains(codeLower) || (!enLower.isEmpty() && lower.contains(enLower))
                    || (!ko.isEmpty() && heading.contains(ko))) {
                return entry.code().value();
            }
        }
        return fallback;
    }

    private static WorkRuleLevel detectLevel(String text) {
        String upper = text.toUpperCase(Locale.ROOT);
        if (upper.contains("MUST") || text.contains("반드시")) {
            return WorkRuleLevel.MUST;
        }
        return WorkRuleLevel.SHOULD;
    }
}
