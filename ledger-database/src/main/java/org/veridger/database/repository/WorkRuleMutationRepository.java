// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.workrule.RulesRevision;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleProposalTarget;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * Mutating repository for work-rule structural locks, sets, drafts, proposals, immutable published revisions, and
 * project heads. Never issues {@code SELECT FOR UPDATE}/{@code FOR SHARE} and never updates or deletes any immutable
 * table ({@code work_rule_ver}, {@code work_rule_ver_phase}, {@code work_rule_rev}, {@code work_rule_rev_item},
 * {@code project_rules_rev}, {@code project_rules_rev_set}).
 */
@Repository
@Validated
@RequiredArgsConstructor
public class WorkRuleMutationRepository {

    private final JdbcClient jdbc;

    // ---- locks (conditional UPDATEs mutating real columns, TXP-002 compliant) ----

    /** Acquires the global structural sentinel lock by incrementing {@code work_rule_lock.n}. */
    public void lockSentinel() {
        jdbc.sql("UPDATE work_rule_lock SET n = n + 1 WHERE lock_id = 1").update();
    }

    /** Acquires a row lock on {@code work_rule_set} by incrementing {@code version}. */
    public boolean lockSet(String setCode) {
        return jdbc.sql("UPDATE work_rule_set SET version = version + 1 WHERE set_code = :code")
                .param("code", setCode).update() == 1;
    }

    /**
     * Acquires a row lock on {@code work_rule_set} for a change of its drafts (a draft write or a publication, which
     * clears them), incrementing {@code draft_rev} and {@code version}.
     */
    public boolean lockSetForDraft(String setCode) {
        return jdbc.sql("UPDATE work_rule_set SET draft_rev = draft_rev + 1, version = version + 1 "
                + "WHERE set_code = :code")
                .param("code", setCode).update() == 1;
    }

    /**
     * {@link #lockSetForDraft} conditionally on {@code draft_rev = expectedDraftRev}. Returns false when another change of the
     * drafts committed since the preview.
     */
    public boolean lockSetExpectingDraftRev(String setCode, long expectedDraftRev) {
        return jdbc.sql("UPDATE work_rule_set SET draft_rev = draft_rev + 1, version = version + 1 "
                + "WHERE set_code = :code AND draft_rev = :expected")
                .param("code", setCode).param("expected", expectedDraftRev).update() == 1;
    }

    /** Acquires a row lock on {@code project_rules_head} by incrementing {@code version}. */
    public boolean lockHead(String projectId) {
        return jdbc.sql("UPDATE project_rules_head SET version = version + 1 WHERE project_id = :project")
                .param("project", projectId).update() == 1;
    }

    // ---- namespace & sets ----

    public void insertNamespace(String code, WorkRuleSetKind kind) {
        jdbc.sql("INSERT INTO code_namespace (code, kind) VALUES (:code, :kind)")
                .param("code", code).param("kind", kind.name()).update();
    }

    /** The set of a project: it belongs to that project alone. */
    public void insertProjectSet(String setCode, String projectId, String name) {
        insertSet(setCode, WorkRuleSetKind.PROJECT, projectId, name);
    }

    /** A shared set: it belongs to no project and starts in none. */
    public void insertSharedSet(String setCode, String name) {
        insertSet(setCode, WorkRuleSetKind.SHARED, null, name);
    }

    private void insertSet(String setCode, WorkRuleSetKind kind, @Nullable String projectId, String name) {
        jdbc.sql("INSERT INTO work_rule_set (set_code, kind, project_id, name, all_projects, next_rule_no, "
                + "next_proposal_no, draft_rev, state, version) "
                + "VALUES (:code, :kind, :project, :name, :all, 0, 0, 0, :state, 0)")
                .param("code", setCode)
                .param("kind", kind.name())
                .param("state", WorkRuleSetState.ACTIVE.token())
                .param("project", projectId)
                .param("name", name)
                .param("all", 0)
                .update();
    }

    public void updateSetName(String setCode, String name) {
        jdbc.sql("UPDATE work_rule_set SET name = :name, version = version + 1 WHERE set_code = :code")
                .param("name", name).param("code", setCode).update();
    }

    public void updateSetState(String setCode, WorkRuleSetState state) {
        jdbc.sql("UPDATE work_rule_set SET state = :state, version = version + 1 WHERE set_code = :code")
                .param("state", state.name()).param("code", setCode).update();
    }

    public void updateSetAllProjects(String setCode, boolean allProjects) {
        jdbc.sql("UPDATE work_rule_set SET all_projects = :all, version = version + 1 WHERE set_code = :code")
                .param("all", allProjects ? 1 : 0).param("code", setCode).update();
    }

    /** Allocates the next rule sequence number for {@code setCode}; caller must hold the set lock. */
    public long nextRuleNo(String setCode) {
        jdbc.sql("UPDATE work_rule_set SET next_rule_no = next_rule_no + 1 WHERE set_code = :code")
                .param("code", setCode).update();
        return jdbc.sql("SELECT next_rule_no FROM work_rule_set WHERE set_code = :code")
                .param("code", setCode).query(Long.class).single();
    }

    /** Allocates the next proposal sequence number for {@code setCode}; caller must hold the set lock. */
    public long nextProposalNo(String setCode) {
        jdbc.sql("UPDATE work_rule_set SET next_proposal_no = next_proposal_no + 1 WHERE set_code = :code")
                .param("code", setCode).update();
        return jdbc.sql("SELECT next_proposal_no FROM work_rule_set WHERE set_code = :code")
                .param("code", setCode).query(Long.class).single();
    }

    // ---- shared set links ----

    public boolean insertSetLink(String projectId, String setCode, int sortOrder) {
        return jdbc.sql("INSERT INTO work_rule_set_project (project_id, set_code, sort_order) "
                + "SELECT p.id, :code, :sort FROM project p WHERE p.id = :project "
                + "AND NOT EXISTS (SELECT 1 FROM work_rule_set_project x "
                + "WHERE x.project_id = :project AND x.set_code = :code)")
                .param("project", projectId).param("code", setCode).param("sort", sortOrder).update() == 1;
    }

    public boolean updateSetLinkOrder(String projectId, String setCode, int sortOrder) {
        return jdbc.sql("UPDATE work_rule_set_project SET sort_order = :sort "
                + "WHERE project_id = :project AND set_code = :code")
                .param("sort", sortOrder).param("project", projectId).param("code", setCode).update() == 1;
    }

    public boolean deleteSetLink(String projectId, String setCode) {
        return jdbc.sql("DELETE FROM work_rule_set_project WHERE project_id = :project AND set_code = :code")
                .param("project", projectId).param("code", setCode).update() == 1;
    }

    public void deleteAllLinksOfSet(String setCode) {
        jdbc.sql("DELETE FROM work_rule_set_project WHERE set_code = :code")
                .param("code", setCode).update();
    }

    // ---- drafts ----

    public void insertDraft(String ruleId, String setCode, WorkRuleDraftAction action, WorkRuleLevel level,
            WorkRuleRole role, String kindCode, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId, int sortOrder, String title, String body,
            List<WorkRulePhase> phases, @Nullable String originAuthor, @Nullable String originProposalId) {
        jdbc.sql("INSERT INTO work_rule_draft (rule_id, set_code, ref_rule_id, action, level, role, kind_code, "
                + "adr_ref, source_quote, overrides_rule_id, sort_order, title, body, phases, origin_author, "
                + "origin_proposal_id, version) "
                + "VALUES (:id, :set, :ref, :action, :level, :role, :kind, :adr, :quote, :ovr, :sort, :title, :body, "
                + ":phases, :originAuthor, :originProposal, 0)")
                .param("id", ruleId)
                .param("set", setCode)
                .param("ref", changedRule(action, ruleId))
                .param("action", action.name())
                .param("level", level.name())
                .param("role", role.name())
                .param("kind", kindCode)
                .param("adr", adrRef)
                .param("quote", sourceQuote)
                .param("ovr", overridesRuleId)
                .param("sort", sortOrder)
                .param("title", title)
                .param("body", body)
                .param("phases", WorkRulePhase.encode(phases))
                .param("originAuthor", originAuthor)
                .param("originProposal", originProposalId)
                .update();
    }

    public boolean updateDraft(String ruleId, String setCode, WorkRuleDraftAction action, WorkRuleLevel level,
            WorkRuleRole role, String kindCode, @Nullable String adrRef, @Nullable String sourceQuote,
            @Nullable String overridesRuleId, int sortOrder, String title, String body, List<WorkRulePhase> phases,
            @Nullable String originAuthor, @Nullable String originProposalId) {
        return jdbc.sql("UPDATE work_rule_draft SET ref_rule_id = :ref, action = :action, level = :level, "
                + "role = :role, kind_code = :kind, adr_ref = :adr, source_quote = :quote, "
                + "overrides_rule_id = :ovr, sort_order = :sort, title = :title, body = :body, phases = :phases, "
                + "origin_author = :originAuthor, origin_proposal_id = :originProposal, version = version + 1 "
                + "WHERE rule_id = :id AND set_code = :set")
                .param("ref", changedRule(action, ruleId))
                .param("action", action.name())
                .param("level", level.name())
                .param("role", role.name())
                .param("kind", kindCode)
                .param("adr", adrRef)
                .param("quote", sourceQuote)
                .param("ovr", overridesRuleId)
                .param("sort", sortOrder)
                .param("title", title)
                .param("body", body)
                .param("phases", WorkRulePhase.encode(phases))
                .param("originAuthor", originAuthor)
                .param("originProposal", originProposalId)
                .param("id", ruleId)
                .param("set", setCode)
                .update() == 1;
    }

    /** The published rule that a draft changes or retires: a draft that adds a rule has none yet. */
    private static @Nullable String changedRule(WorkRuleDraftAction action, String ruleId) {
        return action == WorkRuleDraftAction.ADD ? null : ruleId;
    }

    public boolean deleteDraft(String ruleId, String setCode) {
        return jdbc.sql("DELETE FROM work_rule_draft WHERE rule_id = :id AND set_code = :set")
                .param("id", ruleId).param("set", setCode).update() == 1;
    }

    public int deleteAllDraftsOfSet(String setCode) {
        return jdbc.sql("DELETE FROM work_rule_draft WHERE set_code = :set")
                .param("set", setCode).update();
    }

    // ---- rules & immutable published versions / revisions ----

    public void insertRule(String ruleId, String setCode, @Positive long verNo, WorkRuleSetState state) {
        jdbc.sql("INSERT INTO work_rule (rule_id, set_code, ver_no, state, version) "
                + "VALUES (:id, :set, :ver, :state, 0)")
                .param("id", ruleId).param("set", setCode).param("ver", verNo).param("state", state.name()).update();
    }

    public void updateRulePointer(String ruleId, @Positive long verNo, WorkRuleSetState state) {
        jdbc.sql("UPDATE work_rule SET ver_no = :ver, state = :state, version = version + 1 WHERE rule_id = :id")
                .param("ver", verNo).param("state", state.name()).param("id", ruleId).update();
    }

    public void insertRuleVer(@Valid RuleVerRow rule) {
        jdbc.sql("INSERT INTO work_rule_ver (rule_id, ver_no, level, role, kind_code, adr_ref, source_quote, "
                + "overrides_rule_id, sort_order, title, body, created_by, created_at) "
                + "VALUES (:id, :ver, :level, :role, :kind, :adr, :quote, :ovr, :sort, :title, :body, :by, :at)")
                .param("id", rule.ruleId())
                .param("ver", rule.verNo())
                .param("level", rule.level().name())
                .param("role", rule.role().name())
                .param("kind", rule.kindCode())
                .param("adr", rule.adrRef())
                .param("quote", rule.sourceQuote())
                .param("ovr", rule.overridesRuleId())
                .param("sort", rule.sortOrder())
                .param("title", rule.title())
                .param("body", rule.body())
                .param("by", rule.createdBy())
                .param("at", UtcTime.toDb(rule.createdAt()))
                .update();
        for (WorkRulePhase phase : WorkRulePhase.canonicalRequired(rule.phases())) {
            jdbc.sql("INSERT INTO work_rule_ver_phase (rule_id, ver_no, phase) VALUES (:id, :ver, :phase)")
                    .param("id", rule.ruleId()).param("ver", rule.verNo()).param("phase", phase.name()).update();
        }
    }

    public void insertSetRev(String setCode, @Positive long revNo, String sha256, String publishedBy, Instant publishedAt,
            String reason, boolean delegated) {
        jdbc.sql("INSERT INTO work_rule_rev (set_code, rev_no, sha256, published_by, published_at, reason, delegated) "
                + "VALUES (:set, :rev, :sha, :by, :at, :reason, :delegated)")
                .param("set", setCode)
                .param("rev", revNo)
                .param("sha", sha256)
                .param("by", publishedBy)
                .param("at", UtcTime.toDb(publishedAt))
                .param("reason", reason)
                .param("delegated", delegated ? 1 : 0)
                .update();
    }

    public void insertSetRevItem(String setCode, long revNo, String ruleId, long verNo) {
        jdbc.sql("INSERT INTO work_rule_rev_item (set_code, rev_no, rule_id, ver_no) "
                + "VALUES (:set, :rev, :rule, :ver)")
                .param("set", setCode).param("rev", revNo).param("rule", ruleId).param("ver", verNo).update();
    }

    // ---- project heads & immutable project revisions ----

    public void insertHead(String projectId, @Valid RulesRevision revision) {
        jdbc.sql("INSERT INTO project_rules_head (project_id, rev_no, sha256, version) "
                + "VALUES (:project, :rev, :sha, 0)")
                .param("project", projectId).param("rev", revision.no()).param("sha", revision.sha256()).update();
    }

    public void updateHead(String projectId, @Valid RulesRevision revision) {
        jdbc.sql("UPDATE project_rules_head SET rev_no = :rev, sha256 = :sha, version = version + 1 "
                + "WHERE project_id = :project")
                .param("rev", revision.no()).param("sha", revision.sha256()).param("project", projectId).update();
    }

    public void insertProjectRev(String projectId, @Positive long revNo, String sha256, Instant createdAt) {
        jdbc.sql("INSERT INTO project_rules_rev (project_id, rev_no, sha256, created_at) "
                + "VALUES (:project, :rev, :sha, :at)")
                .param("project", projectId).param("rev", revNo).param("sha", sha256)
                .param("at", UtcTime.toDb(createdAt)).update();
    }

    public void insertProjectRevSet(String projectId, long revNo, @PositiveOrZero int pos, String setCode, long setRevNo,
            String setSha256) {
        jdbc.sql("INSERT INTO project_rules_rev_set (project_id, rev_no, pos, set_code, set_rev_no, set_sha256) "
                + "VALUES (:project, :rev, :pos, :set, :setRev, :setSha)")
                .param("project", projectId).param("rev", revNo).param("pos", pos)
                .param("set", setCode).param("setRev", setRevNo).param("setSha", setSha256).update();
    }

    // ---- proposals ----

    public void insertProposal(String proposalId, String projectId, String setCode, @Valid WorkRuleProposalTarget target,
            @Nullable WorkRuleLevel level, @Nullable WorkRuleRole role, @Nullable String kindCode, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId, @Nullable String title,
            @Nullable String body, @Nullable List<WorkRulePhase> phases, String reason, String proposedBy,
            Instant proposedAt) {
        String encodedPhases = phases == null || phases.isEmpty() ? null : WorkRulePhase.encode(phases);
        jdbc.sql("INSERT INTO work_rule_proposal (proposal_id, project_id, set_code, action, target_rule_id, "
                + "base_ver_no, level, role, kind_code, adr_ref, source_quote, overrides_rule_id, title, body, phases, "
                + "reason, state, proposed_by, proposed_at, version) "
                + "VALUES (:id, :project, :set, :action, :target, :baseVer, :level, :role, :kind, :adr, :quote, "
                + ":overrides, :title, :body, :phases, :reason, :state, :by, :at, 0)")
                .param("id", proposalId)
                .param("state", WorkRuleProposalState.PENDING.token())
                .param("project", projectId)
                .param("set", setCode)
                .param("action", target.action().name())
                .param("target", target.ruleId())
                .param("baseVer", target.baseVerNo())
                .param("level", level == null ? null : level.name())
                .param("role", role == null ? null : role.name())
                .param("kind", kindCode)
                .param("adr", adrRef)
                .param("quote", sourceQuote)
                .param("overrides", overridesRuleId)
                .param("title", title)
                .param("body", body)
                .param("phases", encodedPhases)
                .param("reason", reason)
                .param("by", proposedBy)
                .param("at", UtcTime.toDb(proposedAt))
                .update();
    }

    public boolean decideProposal(String proposalId, WorkRuleProposalState newState, String decidedBy,
            Instant decidedAt, String decisionReason, long expectedVersion) {
        return jdbc.sql("UPDATE work_rule_proposal SET state = :state, decided_by = :by, decided_at = :at, "
                + "decision_reason = :reason, version = version + 1 "
                + "WHERE proposal_id = :id AND state = :pending AND version = :expected")
                .param("state", newState.name())
                .param("pending", WorkRuleProposalState.PENDING.token())
                .param("by", decidedBy)
                .param("at", UtcTime.toDb(decidedAt))
                .param("reason", decisionReason)
                .param("id", proposalId)
                .param("expected", expectedVersion)
                .update() == 1;
    }
}
