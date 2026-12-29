// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.workrule.WorkRuleModels;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.workrule.WorkRulePhase;

/**
 * Payload records for the work-rule MCP tools ({@code ledger_rules}, {@code ledger_rule_propose},
 * {@code ledger_rules_ack}, {@code ledger_rule_drafts}, {@code ledger_rule_decide}, {@code ledger_rules_publish}),
 * dynamic {@code rules_notice} entries on write responses, and verification rule-check tables.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WorkRuleOutputs {

    /** Dynamic out-of-date acknowledgement notice attached to write responses (never stored in receipts). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RuleNotice(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("rev") long rev,
            @JsonProperty("acked_rev") @JsonInclude(JsonInclude.Include.ALWAYS) @Nullable Long ackedRev) {
    }

    /** Implemented by every write response DTO that carries optional dynamic {@code rules_notice}. */
    public interface Noticeable<T> {
        T withRulesNotice(List<RuleNotice> notices);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CompositionEntry(
            @JsonProperty("set_code") String setCode,
            @JsonProperty("set_rev_no") long setRevNo,
            @JsonProperty("set_sha256") String setSha256) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RuleItem(
            @JsonProperty("id") String id,
            @JsonProperty("set") String set,
            @JsonProperty("ver_no") long verNo,
            @JsonProperty("level") String level,
            @JsonProperty("phases") List<String> phases,
            @JsonProperty("role") String role,
            @JsonProperty("kind_code") String kindCode,
            @JsonProperty("sort_order") int sortOrder,
            @JsonProperty("title") String title,
            @JsonProperty("body") @Nullable String body,
            @JsonProperty("adr_ref") @Nullable String adrRef,
            @JsonProperty("source_quote") @Nullable String sourceQuote,
            @JsonProperty("overrides") @Nullable String overrides) {

        public RuleItem {
            phases = OmittedLists.orEmpty(phases);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RuleChangePair(
            @JsonProperty("id") String id,
            @JsonProperty("from_ver_no") long fromVerNo,
            @JsonProperty("to_ver_no") long toVerNo,
            @JsonProperty("rule") RuleItem rule) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RuleChanges(
            @JsonProperty("added") List<RuleItem> added,
            @JsonProperty("changed") List<RuleChangePair> changed,
            @JsonProperty("retired") List<RuleItem> retired) {

        public RuleChanges {
            added = OmittedLists.orEmpty(added);
            changed = OmittedLists.orEmpty(changed);
            retired = OmittedLists.orEmpty(retired);
        }
    }

    /** Output of {@code ledger_rules} in JSON or deterministic Markdown format. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Rules(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("rules_rev") long rulesRev,
            @JsonProperty("rules_sha256") @JsonInclude(JsonInclude.Include.ALWAYS) @Nullable String rulesSha256,
            @JsonProperty("rules_enforce") String rulesEnforce,
            @JsonProperty("composition") List<CompositionEntry> composition,
            @JsonProperty("rules") @Nullable List<RuleItem> rules,
            @JsonProperty("changes") @Nullable RuleChanges changes,
            @JsonProperty("markdown") @Nullable String markdown) {

        public Rules {
            composition = OmittedLists.orEmpty(composition);
            rules = rules == null ? null : List.copyOf(rules);
        }
    }

    /** Output of {@code ledger_rule_propose}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RuleProposed(
            @JsonProperty("status") WriteStatus status,
            @JsonProperty("proposal_id") String proposalId,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("set_code") String setCode,
            @JsonProperty("action") String action,
            @JsonProperty("history_id") long historyId,
            @JsonProperty("author") @Nullable String author,
            @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<RuleNotice> rulesNotice)
            implements Noticeable<RuleProposed> {

        @Override
        public RuleProposed withRulesNotice(List<RuleNotice> notices) {
            return new RuleProposed(status, proposalId, projectId, setCode, action, historyId, author, login, notices);
        }
    }

    /** Output of {@code ledger_rules_ack}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RulesAcked(
            @JsonProperty("status") WriteStatus status,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("acked_rev") long ackedRev,
            @JsonProperty("rules_sha256") @JsonInclude(JsonInclude.Include.ALWAYS) @Nullable String rulesSha256,
            @JsonProperty("newly_recorded") boolean newlyRecorded,
            @JsonProperty("history_id") @Nullable Long historyId,
            @JsonProperty("author") String author,
            @JsonProperty("login") String login) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DraftItem(
            @JsonProperty("rule_id") String ruleId,
            @JsonProperty("set_code") String setCode,
            @JsonProperty("action") String action,
            @JsonProperty("level") @Nullable String level,
            @JsonProperty("phases") List<String> phases,
            @JsonProperty("role") @Nullable String role,
            @JsonProperty("kind_code") @Nullable String kindCode,
            @JsonProperty("adr_ref") @Nullable String adrRef,
            @JsonProperty("source_quote") @Nullable String sourceQuote,
            @JsonProperty("overrides") @Nullable String overrides,
            @JsonProperty("sort_order") int sortOrder,
            @JsonProperty("title") @Nullable String title,
            @JsonProperty("body") @Nullable String body,
            @JsonProperty("origin_author") @Nullable String originAuthor,
            @JsonProperty("origin_proposal_id") @Nullable String originProposalId,
            @JsonProperty("version") long version) {

        public DraftItem {
            phases = OmittedLists.orEmpty(phases);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DraftDiff(
            @JsonProperty("added") List<DraftItem> added,
            @JsonProperty("changed") List<DraftItem> changed,
            @JsonProperty("retired") List<String> retired) {

        public DraftDiff {
            added = OmittedLists.orEmpty(added);
            changed = OmittedLists.orEmpty(changed);
            retired = OmittedLists.orEmpty(retired);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Proposal(
            @JsonProperty("proposal_id") String proposalId,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("set_code") String setCode,
            @JsonProperty("action") String action,
            @JsonProperty("target_rule_id") @Nullable String targetRuleId,
            @JsonProperty("base_ver_no") @Nullable Long baseVerNo,
            @JsonProperty("current_ver_no") @Nullable Long currentVerNo,
            @JsonProperty("stale") boolean stale,
            @JsonProperty("owner_only_override") boolean ownerOnlyOverride,
            @JsonProperty("level") @Nullable String level,
            @JsonProperty("phases") List<String> phases,
            @JsonProperty("role") @Nullable String role,
            @JsonProperty("kind_code") @Nullable String kindCode,
            @JsonProperty("adr_ref") @Nullable String adrRef,
            @JsonProperty("source_quote") @Nullable String sourceQuote,
            @JsonProperty("overrides") @Nullable String overrides,
            @JsonProperty("title") @Nullable String title,
            @JsonProperty("body") @Nullable String body,
            @JsonProperty("reason") String reason,
            @JsonProperty("state") String state,
            @JsonProperty("proposed_by") String proposedBy,
            @JsonProperty("proposed_at") Instant proposedAt,
            @JsonProperty("decided_by") @Nullable String decidedBy,
            @JsonProperty("decided_at") @Nullable Instant decidedAt,
            @JsonProperty("decision_reason") @Nullable String decisionReason,
            @JsonProperty("version") long version) {

        public Proposal {
            phases = OmittedLists.orEmpty(phases);
        }
    }

    /** Output of signed read {@code ledger_rule_drafts}; always sets {@code untrusted_content = true}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RuleDrafts(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("set_code") String setCode,
            @JsonProperty("draft_rev") @Nullable Long draftRev,
            @JsonProperty("items") List<DraftItem> items,
            @JsonProperty("diff") @Nullable DraftDiff diff,
            @JsonProperty("active_rule_count") @Nullable Integer activeRuleCount,
            @JsonProperty("project_canonical_bytes") @Nullable Integer projectCanonicalBytes,
            @JsonProperty("pending_proposals") List<Proposal> pendingProposals,
            @JsonProperty("own_proposals") List<Proposal> ownProposals,
            @JsonProperty("untrusted_content") boolean untrustedContent) {

        public RuleDrafts {
            items = OmittedLists.orEmpty(items);
            pendingProposals = OmittedLists.orEmpty(pendingProposals);
            ownProposals = OmittedLists.orEmpty(ownProposals);
        }
    }

    /** Output of delegated {@code ledger_rule_decide}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RuleDecided(
            @JsonProperty("status") WriteStatus status,
            @JsonProperty("proposal_id") String proposalId,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("set_code") String setCode,
            @JsonProperty("state") String state,
            @JsonProperty("draft_rev") long draftRev,
            @JsonProperty("history_id") long historyId,
            @JsonProperty("author") @Nullable String author,
            @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<RuleNotice> rulesNotice)
            implements Noticeable<RuleDecided> {

        @Override
        public RuleDecided withRulesNotice(List<RuleNotice> notices) {
            return new RuleDecided(status, proposalId, projectId, setCode, state, draftRev, historyId, author, login,
                    notices);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PublishedRuleVer(
            @JsonProperty("rule_id") String ruleId,
            @JsonProperty("ver_no") long verNo) {
    }

    /** Output of delegated {@code ledger_rules_publish}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RulesPublished(
            @JsonProperty("status") WriteStatus status,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("set_code") String setCode,
            @JsonProperty("set_rev_no") long setRevNo,
            @JsonProperty("set_sha256") String setSha256,
            @JsonProperty("rules_rev") long rulesRev,
            @JsonProperty("rules_sha256") String rulesSha256,
            @JsonProperty("new_versions") List<PublishedRuleVer> newVersions,
            @JsonProperty("author") @Nullable String author,
            @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<RuleNotice> rulesNotice)
            implements Noticeable<RulesPublished> {

        public RulesPublished {
            newVersions = OmittedLists.orEmpty(newVersions);
        }

        @Override
        public RulesPublished withRulesNotice(List<RuleNotice> notices) {
            return new RulesPublished(status, projectId, setCode, setRevNo, setSha256, rulesRev, rulesSha256,
                    newVersions, author, login, notices);
        }
    }

    /** One row of the rule-check table returned on verification and target details. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RuleCheck(
            @JsonProperty("rule_id") String ruleId,
            @JsonProperty("ver_no") long verNo,
            @JsonProperty("title") String title,
            @JsonProperty("level") String level,
            @JsonProperty("status") String status,
            @JsonProperty("checked_ver_no") @Nullable Long checkedVerNo,
            @JsonProperty("actual") @Nullable String actual) {
    }

    public static List<RuleNotice> notices(@Nullable List<WorkRuleModels.RuleNotice> list) {
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        return list.stream().map(n -> new RuleNotice(n.projectId(), n.rev(), n.ackedRev())).toList();
    }

    public static Rules rules(WorkRuleModels.RulesSnapshot s) {
        List<CompositionEntry> comp = s.composition().stream()
                .map(c -> new CompositionEntry(c.setCode(), c.setRevNo(), c.setSha256())).toList();
        if (s.markdown() != null) {
            return new Rules(s.projectId(), s.rulesRev(), s.rulesSha256(), s.rulesEnforce().name(), comp, null, null,
                    s.markdown());
        }
        List<RuleItem> items = s.rules().stream().map(WorkRuleOutputs::ruleItem).toList();
        RuleChanges ch = s.changes() == null ? null : new RuleChanges(
                s.changes().added().stream().map(WorkRuleOutputs::ruleItem).toList(),
                s.changes().changed().stream()
                        .map(p -> new RuleChangePair(p.ruleId(), p.fromVerNo(), p.toVerNo(), ruleItem(p.rule())))
                        .toList(),
                s.changes().retired().stream().map(WorkRuleOutputs::ruleItem).toList());
        return new Rules(s.projectId(), s.rulesRev(), s.rulesSha256(), s.rulesEnforce().name(), comp, items, ch, null);
    }

    private static RuleItem ruleItem(WorkRuleModels.RuleItemView r) {
        return new RuleItem(r.ruleId(), r.setCode(), r.verNo(), r.level().name(),
                r.phases().stream().map(WorkRulePhase::name).toList(), r.role().name(), r.kindCode(), r.sortOrder(),
                r.title(), r.body(), r.adrRef(), r.sourceQuote(), r.overridesRuleId());
    }

    public static RuleProposed proposed(WriteResult.RuleProposeResult r) {
        return new RuleProposed(r.status(), r.proposalId(), r.projectId(), r.setCode(), r.action(), r.historyId(),
                r.author(), r.login(), null);
    }

    public static RulesAcked acked(WriteResult.RulesAckResult r) {
        return new RulesAcked(r.status(), r.projectId(), r.ackedRev(), r.rulesSha256(), r.newlyRecorded(),
                r.historyId(), r.author(), r.login());
    }

    public static RuleDrafts drafts(WorkRuleModels.RuleDraftsView v) {
        List<DraftItem> items = v.items().stream().map(WorkRuleOutputs::draftItem).toList();
        WorkRuleModels.DraftDiff changes = v.diff();
        DraftDiff diff = changes == null ? null : new DraftDiff(
                changes.added().stream().map(WorkRuleOutputs::draftItem).toList(),
                changes.changed().stream().map(WorkRuleOutputs::draftItem).toList(),
                changes.retired());
        List<Proposal> proposals = v.pendingProposals().stream().map(WorkRuleOutputs::proposal).toList();
        return new RuleDrafts(v.projectId(), v.setCode(), v.draftRev(), items, diff, v.activeRuleCount(),
                v.projectCanonicalBytes(), proposals, v.ownProposals().stream().map(WorkRuleOutputs::proposal).toList(),
                v.untrustedContent());
    }

    private static DraftItem draftItem(WorkRuleModels.DraftItemView d) {
        return new DraftItem(d.ruleId(), d.setCode(), d.action().name(),
                d.level().name(),
                d.phases().stream().map(WorkRulePhase::name).toList(),
                d.role().name(),
                d.kindCode(), d.adrRef(), d.sourceQuote(), d.overridesRuleId(), d.sortOrder(), d.title(), d.body(),
                d.originAuthor(), d.originProposalId(), d.version());
    }

    private static Proposal proposal(WorkRuleModels.ProposalView p) {
        return new Proposal(p.proposalId(), p.projectId(), p.setCode(), p.action().name(), p.targetRuleId(),
                p.baseVerNo(), p.currentVerNo(), p.stale(), p.ownerOnlyOverride(),
                p.level() == null ? null : p.level().name(),
                p.phases().stream().map(WorkRulePhase::name).toList(),
                p.role() == null ? null : p.role().name(),
                p.kindCode(), p.adrRef(), p.sourceQuote(), p.overridesRuleId(), p.title(), p.body(), p.reason(),
                p.state().name(), p.proposedBy(), p.proposedAt(), p.decidedBy(), p.decidedAt(), p.decisionReason(), p.version());
    }

    public static RuleDecided decided(WriteResult.RuleDecideResult r) {
        return new RuleDecided(r.status(), r.proposalId(), r.projectId(), r.setCode(), r.state(), r.draftRev(),
                r.historyId(), r.author(), r.login(), null);
    }

    public static RulesPublished published(WriteResult.RulesPublishResult r) {
        return new RulesPublished(r.status(), r.projectId(), r.setCode(), r.setRevNo(), r.setSha256(), r.rulesRev(),
                r.rulesSha256(),
                r.newVersions().stream().map(v -> new PublishedRuleVer(v.ruleId(), v.verNo())).toList(),
                r.author(), r.login(), null);
    }

    public static List<RuleCheck> ruleChecks(@Nullable List<WorkRuleModels.RuleCheckRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream().map(r -> new RuleCheck(r.ruleId(), r.verNo(), r.title(), r.level().name(), r.status(),
                r.checkedVerNo(), r.actual())).toList();
    }
}
