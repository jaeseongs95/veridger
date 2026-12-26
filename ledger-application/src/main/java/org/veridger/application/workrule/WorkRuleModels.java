// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.time.Instant;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * Application-layer DTOs for project work rules, sets, drafts, proposals, revisions, acknowledgements, and enforcement.
 * Kept free of database repository types to satisfy {@code AWM-05}/{@code AWM-06}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WorkRuleModels {

    private static <T> List<T> listOf(@Nullable List<T> given) {
        return given == null ? List.of() : List.copyOf(given);
    }

    public record RuleSetView(String setCode, WorkRuleSetKind kind, @Nullable String projectId, String name,
            boolean allProjects, long draftRev, WorkRuleSetState state, long version, @Nullable Long latestRevNo,
            @Nullable String latestSha256, int linkedProjectCount) {
    }

    public record LinkedSetView(String setCode, String name, int sortOrder, @Nullable Long latestRevNo,
            WorkRuleSetState state) {
    }

    public record RuleItemView(String ruleId, String setCode, long verNo, WorkRuleLevel level,
            List<WorkRulePhase> phases, WorkRuleRole role, String kindCode, int sortOrder, String title,
            @Nullable String body, @Nullable String adrRef, @Nullable String sourceQuote,
            @Nullable String overridesRuleId, String createdBy, Instant createdAt) {

        public RuleItemView(String ruleId, String setCode, long verNo, WorkRuleLevel level,
                @Nullable List<WorkRulePhase> phases, WorkRuleRole role, String kindCode, int sortOrder, String title,
                @Nullable String body, @Nullable String adrRef, @Nullable String sourceQuote,
                @Nullable String overridesRuleId, String createdBy, Instant createdAt) {
            this.ruleId = ruleId;
            this.setCode = setCode;
            this.verNo = verNo;
            this.level = level;
            this.phases = listOf(phases);
            this.role = role;
            this.kindCode = kindCode;
            this.sortOrder = sortOrder;
            this.title = title;
            this.body = body;
            this.adrRef = adrRef;
            this.sourceQuote = sourceQuote;
            this.overridesRuleId = overridesRuleId;
            this.createdBy = createdBy;
            this.createdAt = createdAt;
        }
    }

    public record CompositionEntry(String setCode, long setRevNo, String setSha256) {
    }

    public record RuleChangePair(String ruleId, long fromVerNo, long toVerNo, RuleItemView rule) {
    }

    public record RuleChanges(List<RuleItemView> added, List<RuleChangePair> changed, List<RuleItemView> retired) {

        public RuleChanges(@Nullable List<RuleItemView> added, @Nullable List<RuleChangePair> changed,
                @Nullable List<RuleItemView> retired) {
            this.added = listOf(added);
            this.changed = listOf(changed);
            this.retired = listOf(retired);
        }
    }

    public record RulesSnapshot(String projectId, long rulesRev, @Nullable String rulesSha256,
            RulesEnforce rulesEnforce, List<CompositionEntry> composition, List<RuleItemView> rules,
            @Nullable RuleChanges changes, @Nullable String markdown) {

        public RulesSnapshot(String projectId, long rulesRev, @Nullable String rulesSha256,
                RulesEnforce rulesEnforce, @Nullable List<CompositionEntry> composition,
                @Nullable List<RuleItemView> rules, @Nullable RuleChanges changes, @Nullable String markdown) {
            this.projectId = projectId;
            this.rulesRev = rulesRev;
            this.rulesSha256 = rulesSha256;
            this.rulesEnforce = rulesEnforce;
            this.composition = listOf(composition);
            this.rules = listOf(rules);
            this.changes = changes;
            this.markdown = markdown;
        }
    }

    public record RuleNotice(String projectId, long rev, @Nullable Long ackedRev) {
    }

    public record DraftItemView(String ruleId, String setCode, WorkRuleDraftAction action, WorkRuleLevel level,
            List<WorkRulePhase> phases, WorkRuleRole role, String kindCode, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId, int sortOrder, String title, String body,
            @Nullable String originAuthor, @Nullable String originProposalId, long version) {

        public DraftItemView(String ruleId, String setCode, WorkRuleDraftAction action, WorkRuleLevel level,
                @Nullable List<WorkRulePhase> phases, WorkRuleRole role, String kindCode, @Nullable String adrRef,
                @Nullable String sourceQuote, @Nullable String overridesRuleId, int sortOrder, String title,
                String body, @Nullable String originAuthor, @Nullable String originProposalId, long version) {
            this.ruleId = ruleId;
            this.setCode = setCode;
            this.action = action;
            this.level = level;
            this.phases = listOf(phases);
            this.role = role;
            this.kindCode = kindCode;
            this.adrRef = adrRef;
            this.sourceQuote = sourceQuote;
            this.overridesRuleId = overridesRuleId;
            this.sortOrder = sortOrder;
            this.title = title;
            this.body = body;
            this.originAuthor = originAuthor;
            this.originProposalId = originProposalId;
            this.version = version;
        }
    }

    public record ProposalView(String proposalId, String projectId, String setCode, WorkRuleDraftAction action,
            @Nullable String targetRuleId, @Nullable Long baseVerNo, @Nullable Long currentVerNo, boolean stale,
            boolean ownerOnlyOverride, @Nullable WorkRuleLevel level, List<WorkRulePhase> phases,
            @Nullable WorkRuleRole role, @Nullable String kindCode, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId, @Nullable String title,
            @Nullable String body, String reason, WorkRuleProposalState state, String proposedBy, Instant proposedAt,
            @Nullable String decidedBy, @Nullable Instant decidedAt, @Nullable String decisionReason, long version) {

        public ProposalView(String proposalId, String projectId, String setCode, WorkRuleDraftAction action,
                @Nullable String targetRuleId, @Nullable Long baseVerNo, @Nullable Long currentVerNo, boolean stale,
                boolean ownerOnlyOverride, @Nullable WorkRuleLevel level, @Nullable List<WorkRulePhase> phases,
                @Nullable WorkRuleRole role, @Nullable String kindCode, @Nullable String adrRef,
                @Nullable String sourceQuote, @Nullable String overridesRuleId, @Nullable String title,
                @Nullable String body, String reason, WorkRuleProposalState state, String proposedBy,
                Instant proposedAt, @Nullable String decidedBy, @Nullable Instant decidedAt,
                @Nullable String decisionReason, long version) {
            this.proposalId = proposalId;
            this.projectId = projectId;
            this.setCode = setCode;
            this.action = action;
            this.targetRuleId = targetRuleId;
            this.baseVerNo = baseVerNo;
            this.currentVerNo = currentVerNo;
            this.stale = stale;
            this.ownerOnlyOverride = ownerOnlyOverride;
            this.level = level;
            this.phases = listOf(phases);
            this.role = role;
            this.kindCode = kindCode;
            this.adrRef = adrRef;
            this.sourceQuote = sourceQuote;
            this.overridesRuleId = overridesRuleId;
            this.title = title;
            this.body = body;
            this.reason = reason;
            this.state = state;
            this.proposedBy = proposedBy;
            this.proposedAt = proposedAt;
            this.decidedBy = decidedBy;
            this.decidedAt = decidedAt;
            this.decisionReason = decisionReason;
            this.version = version;
        }
    }

    public record SetRevView(String setCode, long revNo, String sha256, String publishedBy, Instant publishedAt,
            String reason, boolean delegated) {
    }

    public record DraftDiff(List<DraftItemView> added, List<DraftItemView> changed, List<String> retired) {

        public DraftDiff(@Nullable List<DraftItemView> added, @Nullable List<DraftItemView> changed,
                @Nullable List<String> retired) {
            this.added = listOf(added);
            this.changed = listOf(changed);
            this.retired = listOf(retired);
        }
    }

    public record ProjectLimitStatus(String projectId, int totalRules, int canonicalBytes, boolean exceeded) {
    }

    public record PublishPreview(String setCode, long draftRev, boolean noChange, int activeRuleCount,
            int maxActiveRules, int maxCanonicalBytes, int maxObservedBytes, boolean limitExceeded, DraftDiff diff,
            List<ProjectLimitStatus> affectedProjects, List<String> exceededProjects) {

        public PublishPreview(String setCode, long draftRev, boolean noChange, int activeRuleCount,
                int maxActiveRules, int maxCanonicalBytes, int maxObservedBytes, boolean limitExceeded, DraftDiff diff,
                @Nullable List<ProjectLimitStatus> affectedProjects, @Nullable List<String> exceededProjects) {
            this.setCode = setCode;
            this.draftRev = draftRev;
            this.noChange = noChange;
            this.activeRuleCount = activeRuleCount;
            this.maxActiveRules = maxActiveRules;
            this.maxCanonicalBytes = maxCanonicalBytes;
            this.maxObservedBytes = maxObservedBytes;
            this.limitExceeded = limitExceeded;
            this.diff = diff;
            this.affectedProjects = listOf(affectedProjects);
            this.exceededProjects = listOf(exceededProjects);
        }
    }

    public record AffectedProjectRev(String projectId, long rulesRev, String rulesSha256) {
    }

    public record PublishedRuleVer(String ruleId, long verNo) {
    }

    public record PublishResult(String setCode, long setRevNo, String setSha256,
            List<AffectedProjectRev> affectedProjects, List<PublishedRuleVer> newVersions) {

        public PublishResult(String setCode, long setRevNo, String setSha256,
                @Nullable List<AffectedProjectRev> affectedProjects, @Nullable List<PublishedRuleVer> newVersions) {
            this.setCode = setCode;
            this.setRevNo = setRevNo;
            this.setSha256 = setSha256;
            this.affectedProjects = listOf(affectedProjects);
            this.newVersions = listOf(newVersions);
        }
    }

    public record AckView(String projectId, String authorId, long revNo, String sha256, Instant ackedAt,
            boolean behind) {
    }

    public record RuleCheckRow(String ruleId, long verNo, String title, WorkRuleLevel level, String status,
            @Nullable Long checkedVerNo, @Nullable String actual) {
    }

    public record RuleViolationView(String ruleId, String setCode, String title, List<String> issueIds) {

        public RuleViolationView(String ruleId, String setCode, String title, @Nullable List<String> issueIds) {
            this.ruleId = ruleId;
            this.setCode = setCode;
            this.title = title;
            this.issueIds = listOf(issueIds);
        }
    }

    public record RuleDraftsView(String projectId, String setCode, long draftRev, List<DraftItemView> items,
            DraftDiff diff, int activeRuleCount, int maxActiveRules, int projectCanonicalBytes, int maxCanonicalBytes,
            List<ProposalView> pendingProposals, boolean untrustedContent) {

        public RuleDraftsView(String projectId, String setCode, long draftRev, @Nullable List<DraftItemView> items,
                DraftDiff diff, int activeRuleCount, int maxActiveRules, int projectCanonicalBytes,
                int maxCanonicalBytes, @Nullable List<ProposalView> pendingProposals, boolean untrustedContent) {
            this.projectId = projectId;
            this.setCode = setCode;
            this.draftRev = draftRev;
            this.items = listOf(items);
            this.diff = diff;
            this.activeRuleCount = activeRuleCount;
            this.maxActiveRules = maxActiveRules;
            this.projectCanonicalBytes = projectCanonicalBytes;
            this.maxCanonicalBytes = maxCanonicalBytes;
            this.pendingProposals = listOf(pendingProposals);
            this.untrustedContent = untrustedContent;
        }
    }

    public record DraftInput(@Nullable String ruleId, @Nullable WorkRuleDraftAction action, @Nullable String level,
            @Nullable List<String> phases, @Nullable String role, @Nullable String kindCode, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId, @Nullable Integer sortOrder,
            @Nullable String title, @Nullable String body) {

        public DraftInput {
            phases = listOf(phases);
        }
    }

    /**
     * The {@code ADD} drafts of an import, or those that it would make. {@code draftRev} is the revision of the drafts of the set
     * after the import, or the one that the preview read.
     */
    public record ImportedDrafts(String setCode, long draftRev, List<DraftItemView> items) {

        public ImportedDrafts(String setCode, long draftRev, @Nullable List<DraftItemView> items) {
            this.setCode = setCode;
            this.draftRev = draftRev;
            this.items = listOf(items);
        }
    }

    /** The published rules of a project as one Markdown document. */
    public record RulesExport(String projectId, long rulesRev, @Nullable String rulesSha256, String lang, String content) {
    }

    /**
     * Whether an exported document still is the export of the published rules, in the language of its header.
     * {@code firstDifferentLine} is 0 when it is.
     */
    public record ExportComparison(String projectId, String lang, boolean matches, int firstDifferentLine) {
    }

    public record RevertResult(String setCode, long targetRevNo, long draftRev, int deletedDrafts, int createdDrafts) {
    }

    public record MissingRule(String ruleId, long verNo, String title) {
    }

    public record RuleCheckStatus(boolean enforced, long rulesRev, List<MissingRule> missing) {

        public RuleCheckStatus(boolean enforced, long rulesRev, @Nullable List<MissingRule> missing) {
            this.enforced = enforced;
            this.rulesRev = rulesRev;
            this.missing = listOf(missing);
        }

        public boolean hasMissing() {
            return enforced && !missing.isEmpty();
        }
    }
}
