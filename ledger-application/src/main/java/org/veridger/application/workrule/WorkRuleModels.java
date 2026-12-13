// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.time.Instant;
import java.util.List;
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
public final class WorkRuleModels {

    private WorkRuleModels() {
    }

    public record RuleSetView(String setCode, WorkRuleSetKind kind, String projectId, String name, boolean allProjects,
            long draftRev, WorkRuleSetState state, long version, Long latestRevNo, String latestSha256,
            int linkedProjectCount) {
    }

    public record LinkedSetView(String setCode, String name, int sortOrder, Long latestRevNo,
            WorkRuleSetState state) {
    }

    public record RuleItemView(String ruleId, String setCode, long verNo, WorkRuleLevel level,
            List<WorkRulePhase> phases, WorkRuleRole role, String kindCode, int sortOrder, String title, String body,
            String adrRef, String sourceQuote, String overridesRuleId, String createdBy, Instant createdAt) {

        public RuleItemView {
            phases = phases == null ? List.of() : List.copyOf(phases);
        }
    }

    public record CompositionEntry(String setCode, long setRevNo, String setSha256) {
    }

    public record RuleChangePair(String ruleId, long fromVerNo, long toVerNo, RuleItemView rule) {
    }

    public record RuleChanges(List<RuleItemView> added, List<RuleChangePair> changed, List<RuleItemView> retired) {

        public RuleChanges {
            added = added == null ? List.of() : List.copyOf(added);
            changed = changed == null ? List.of() : List.copyOf(changed);
            retired = retired == null ? List.of() : List.copyOf(retired);
        }
    }

    public record RulesSnapshot(String projectId, long rulesRev, String rulesSha256, RulesEnforce rulesEnforce,
            List<CompositionEntry> composition, List<RuleItemView> rules, RuleChanges changes, String markdown) {

        public RulesSnapshot {
            composition = composition == null ? List.of() : List.copyOf(composition);
            rules = rules == null ? List.of() : List.copyOf(rules);
        }
    }

    public record RuleNotice(String projectId, long rev, Long ackedRev) {
    }

    public record DraftItemView(String ruleId, String setCode, WorkRuleDraftAction action, WorkRuleLevel level,
            List<WorkRulePhase> phases, WorkRuleRole role, String kindCode, String adrRef, String sourceQuote,
            String overridesRuleId, int sortOrder, String title, String body, String originAuthor,
            String originProposalId, long version) {

        public DraftItemView {
            phases = phases == null ? List.of() : List.copyOf(phases);
        }
    }

    public record ProposalView(String proposalId, String projectId, String setCode, WorkRuleDraftAction action,
            String targetRuleId, Long baseVerNo, Long currentVerNo, boolean stale, boolean ownerOnlyOverride,
            WorkRuleLevel level, List<WorkRulePhase> phases, WorkRuleRole role, String kindCode, String adrRef,
            String sourceQuote, String overridesRuleId, String title, String body, String reason,
            WorkRuleProposalState state, String proposedBy, Instant proposedAt, String decidedBy, Instant decidedAt,
            String decisionReason, long version) {

        public ProposalView {
            phases = phases == null ? List.of() : List.copyOf(phases);
        }
    }

    public record SetRevView(String setCode, long revNo, String sha256, String publishedBy, Instant publishedAt,
            String reason, boolean delegated) {
    }

    public record DraftDiff(List<DraftItemView> added, List<DraftItemView> changed, List<String> retired) {

        public DraftDiff {
            added = added == null ? List.of() : List.copyOf(added);
            changed = changed == null ? List.of() : List.copyOf(changed);
            retired = retired == null ? List.of() : List.copyOf(retired);
        }
    }

    public record ProjectLimitStatus(String projectId, int totalRules, int canonicalBytes, boolean exceeded) {
    }

    public record PublishPreview(String setCode, long draftRev, boolean noChange, int activeRuleCount,
            int maxActiveRules, int maxCanonicalBytes, int maxObservedBytes, boolean limitExceeded, DraftDiff diff,
            List<ProjectLimitStatus> affectedProjects, List<String> exceededProjects) {

        public PublishPreview {
            affectedProjects = affectedProjects == null ? List.of() : List.copyOf(affectedProjects);
            exceededProjects = exceededProjects == null ? List.of() : List.copyOf(exceededProjects);
        }
    }

    public record AffectedProjectRev(String projectId, long rulesRev, String rulesSha256) {
    }

    public record PublishedRuleVer(String ruleId, long verNo) {
    }

    public record PublishResult(String setCode, long setRevNo, String setSha256,
            List<AffectedProjectRev> affectedProjects, List<PublishedRuleVer> newVersions) {

        public PublishResult {
            affectedProjects = affectedProjects == null ? List.of() : List.copyOf(affectedProjects);
            newVersions = newVersions == null ? List.of() : List.copyOf(newVersions);
        }
    }

    public record AckView(String projectId, String authorId, long revNo, String sha256, Instant ackedAt,
            boolean behind) {
    }

    public record RuleCheckRow(String ruleId, long verNo, String title, WorkRuleLevel level, String status,
            Long checkedVerNo, String actual) {
    }

    public record RuleViolationView(String ruleId, String setCode, String title, List<String> issueIds) {

        public RuleViolationView {
            issueIds = issueIds == null ? List.of() : List.copyOf(issueIds);
        }
    }

    public record RuleDraftsView(String projectId, String setCode, long draftRev, List<DraftItemView> items,
            DraftDiff diff, int activeRuleCount, int maxActiveRules, int projectCanonicalBytes, int maxCanonicalBytes,
            List<ProposalView> pendingProposals, boolean untrustedContent) {

        public RuleDraftsView {
            items = items == null ? List.of() : List.copyOf(items);
            pendingProposals = pendingProposals == null ? List.of() : List.copyOf(pendingProposals);
        }
    }

    public record DraftInput(String ruleId, WorkRuleDraftAction action, String level, List<String> phases, String role,
            String kindCode, String adrRef, String sourceQuote, String overridesRuleId, Integer sortOrder, String title,
            String body) {

        public DraftInput {
            phases = phases == null ? List.of() : List.copyOf(phases);
        }
    }

    public record RevertResult(String setCode, long targetRevNo, long draftRev, int deletedDrafts, int createdDrafts) {
    }

    public record MissingRule(String ruleId, long verNo, String title) {
    }

    public record RuleCheckStatus(boolean enforced, long rulesRev, List<MissingRule> missing) {

        public RuleCheckStatus {
            missing = missing == null ? List.of() : List.copyOf(missing);
        }

        public boolean hasMissing() {
            return enforced && !missing.isEmpty();
        }
    }
}
