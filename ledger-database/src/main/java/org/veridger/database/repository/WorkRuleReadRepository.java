// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.constraints.Positive;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * Pure read-only queries for work rules, sets, immutable revisions, drafts, proposals, acknowledgements, and waivers.
 * Contains zero mutating SQL so write-gate and acknowledgement paths cannot mutate {@code project_rules_head}.
 */
@Repository
@RequiredArgsConstructor
public class WorkRuleReadRepository {

    public record HeadRow(String projectId, long revNo, @Nullable String sha256, long version) {
    }

    public record SetRow(String setCode, WorkRuleSetKind kind, @Nullable String projectId, String name,
            boolean allProjects, long nextRuleNo, long nextProposalNo, long draftRev, WorkRuleSetState state,
            long version) {
    }

    public record LinkedSetRow(String projectId, String setCode, int sortOrder) {
    }

    public record RuleRow(String ruleId, String setCode, long verNo, WorkRuleSetState state, long version) {
    }

    public record RuleVerRow(String ruleId, String setCode, @Positive long verNo, WorkRuleLevel level, WorkRuleRole role,
            String kindCode, @Nullable String adrRef, @Nullable String sourceQuote, @Nullable String overridesRuleId,
            int sortOrder, List<WorkRulePhase> phases, String title, String body, String createdBy,
            Instant createdAt) implements SelfConsistent {

        @Override
        public List<ValidationIssue> inconsistencies() {
            return new Inconsistencies()
                    .when(Objects.equals(overridesRuleId, ruleId), "overrides_rule_id",
                            ValidationReason.WORK_RULE_OVERRIDE_INVALID, ruleId)
                    .list();
        }

        public RuleVerRow {
            phases = List.copyOf(phases);
        }
    }

    public record SetRevRow(String setCode, long revNo, String sha256, String publishedBy, Instant publishedAt,
            String reason, boolean delegated) {
    }

    public record RevSetRow(String projectId, long revNo, int pos, String setCode, long setRevNo, String setSha256) {
    }

    public record DraftRow(String ruleId, String setCode, @Nullable String refRuleId, WorkRuleDraftAction action,
            WorkRuleLevel level, WorkRuleRole role, String kindCode, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId, int sortOrder, String title, String body,
            List<WorkRulePhase> phases, @Nullable String originAuthor, @Nullable String originProposalId,
            long version) {

        public DraftRow {
            phases = List.copyOf(phases);
        }
    }

    public record ProposalRow(String proposalId, String projectId, String setCode, WorkRuleDraftAction action,
            @Nullable String targetRuleId, @Nullable Long baseVerNo, @Nullable WorkRuleLevel level,
            @Nullable WorkRuleRole role, @Nullable String kindCode, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId, @Nullable String title,
            @Nullable String body, @Nullable List<WorkRulePhase> phases, String reason, WorkRuleProposalState state,
            String proposedBy, Instant proposedAt, @Nullable String decidedBy, @Nullable Instant decidedAt,
            @Nullable String decisionReason, long version) {

        public ProposalRow {
            phases = phases == null ? List.of() : List.copyOf(phases);
        }
    }

    public record AckRow(String projectId, String authorId, long revNo, String sha256, Instant ackedAt) {
    }

    public record WaiverRow(long historyId, String projectId, DeliverableTarget targetEntity, String targetId,
            String toState, long rulesRev, String missingRules, String reason, String waivedBy, Instant waivedAt) {
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public long sentinelValue() {
        return jdbc.sql("SELECT n FROM work_rule_lock WHERE lock_id = 1").query(Long.class).single();
    }

    public Optional<HeadRow> findHead(String projectId) {
        return jdbc.sql("SELECT project_id, rev_no, sha256, version FROM project_rules_head WHERE project_id = :project")
                .param("project", projectId)
                .query((rs, _) -> headRow(rs))
                .optional();
    }

    /** Whether any project has published rules; while none has, no write has a notice to compute. */
    public boolean anyPublished() {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM project_rules_head WHERE rev_no > 0)").query(Boolean.class)
                .single();
    }

    public Map<String, HeadRow> findAllHeads() {
        Map<String, HeadRow> out = new LinkedHashMap<>();
        jdbc.sql("SELECT project_id, rev_no, sha256, version FROM project_rules_head ORDER BY project_id")
                .query((rs, _) -> headRow(rs)).list()
                .forEach(row -> out.put(row.projectId(), row));
        return out;
    }

    public List<RevSetRow> compositionOf(String projectId, long revNo) {
        if (revNo <= 0) {
            return List.of();
        }
        return jdbc.sql("SELECT project_id, rev_no, pos, set_code, set_rev_no, set_sha256 "
                + "FROM project_rules_rev_set WHERE project_id = :project AND rev_no = :rev ORDER BY pos")
                .param("project", projectId).param("rev", revNo)
                .query((rs, _) -> new RevSetRow(rs.getString("project_id"), rs.getLong("rev_no"),
                        rs.getInt("pos"), rs.getString("set_code"), rs.getLong("set_rev_no"),
                        rs.getString("set_sha256")))
                .list();
    }

    public int countActiveRulesInProjectRev(String projectId, long revNo) {
        if (revNo <= 0) {
            return 0;
        }
        return jdbc.sql("SELECT COUNT(*) FROM project_rules_rev_set s "
                + "JOIN work_rule_rev_item i ON i.set_code = s.set_code AND i.rev_no = s.set_rev_no "
                + "WHERE s.project_id = :project AND s.rev_no = :rev")
                .param("project", projectId).param("rev", revNo)
                .query(Integer.class).single();
    }

    /**
     * Reads all effective published rules for {@code (projectId, revNo)} exclusively from immutable revision and version
     * tables, ordered by effective set position then {@code (sort_order, rule_id)}.
     */
    public List<RuleVerRow> rulesOfProjectRev(String projectId, long revNo) {
        if (revNo <= 0) {
            return List.of();
        }
        List<RawRuleVer> raw = jdbc.sql("SELECT s.set_code, v.rule_id, v.ver_no, v.level, v.role, v.kind_code, "
                + "v.adr_ref, v.source_quote, v.overrides_rule_id, v.sort_order, v.title, v.body, v.created_by, "
                + "v.created_at FROM project_rules_rev_set s "
                + "JOIN work_rule_rev_item i ON i.set_code = s.set_code AND i.rev_no = s.set_rev_no "
                + "JOIN work_rule_ver v ON v.rule_id = i.rule_id AND v.ver_no = i.ver_no "
                + "WHERE s.project_id = :project AND s.rev_no = :rev "
                + "ORDER BY s.pos, v.sort_order, v.rule_id")
                .param("project", projectId).param("rev", revNo)
                .query((rs, _) -> rawRuleVer(rs)).list();
        return attachPhases(raw);
    }

    public List<RuleVerRow> rulesOfSetRev(String setCode, long revNo) {
        if (revNo <= 0) {
            return List.of();
        }
        List<RawRuleVer> raw = jdbc.sql("SELECT i.set_code, v.rule_id, v.ver_no, v.level, v.role, v.kind_code, "
                + "v.adr_ref, v.source_quote, v.overrides_rule_id, v.sort_order, v.title, v.body, v.created_by, "
                + "v.created_at FROM work_rule_rev_item i "
                + "JOIN work_rule_ver v ON v.rule_id = i.rule_id AND v.ver_no = i.ver_no "
                + "WHERE i.set_code = :code AND i.rev_no = :rev ORDER BY v.sort_order, v.rule_id")
                .param("code", setCode).param("rev", revNo)
                .query((rs, _) -> rawRuleVer(rs)).list();
        return attachPhases(raw);
    }

    public Optional<SetRevRow> latestSetRev(String setCode) {
        String sql = sqlBuilder.applyLimit(
                "SELECT set_code, rev_no, sha256, published_by, published_at, reason, delegated "
                        + "FROM work_rule_rev WHERE set_code = :code ORDER BY rev_no DESC",
                ":row_count");
        return jdbc.sql(sql).param("code", setCode).param("row_count", 1)
                .query((rs, _) -> setRevRow(rs)).optional();
    }

    /** Latest published revision per set code for the given set codes, fetched in bounded {@code IN} chunks. */
    public Map<String, SetRevRow> latestSetRevs(@Nullable Collection<String> setCodes) {
        Map<String, SetRevRow> out = new LinkedHashMap<>();
        if (setCodes == null || setCodes.isEmpty()) {
            return out;
        }
        for (List<String> chunk : InLists.chunks(setCodes)) {
            jdbc.sql("SELECT r.set_code, r.rev_no, r.sha256, r.published_by, r.published_at, r.reason, r.delegated "
                    + "FROM work_rule_rev r WHERE r.set_code IN (:codes) "
                    + "AND r.rev_no = (SELECT MAX(r2.rev_no) FROM work_rule_rev r2 WHERE r2.set_code = r.set_code)")
                    .param("codes", chunk)
                    .query((rs, _) -> setRevRow(rs)).list()
                    .forEach(row -> out.put(row.setCode(), row));
        }
        return out;
    }

    public Optional<SetRevRow> findSetRev(String setCode, long revNo) {
        return jdbc.sql("SELECT set_code, rev_no, sha256, published_by, published_at, reason, delegated "
                + "FROM work_rule_rev WHERE set_code = :code AND rev_no = :rev")
                .param("code", setCode).param("rev", revNo)
                .query((rs, _) -> setRevRow(rs)).optional();
    }

    public List<SetRevRow> setRevisions(String setCode) {
        return jdbc.sql("SELECT set_code, rev_no, sha256, published_by, published_at, reason, delegated "
                + "FROM work_rule_rev WHERE set_code = :code ORDER BY rev_no DESC")
                .param("code", setCode)
                .query((rs, _) -> setRevRow(rs)).list();
    }

    public Optional<SetRow> findSet(String setCode) {
        return jdbc.sql("SELECT set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, "
                + "draft_rev, state, version FROM work_rule_set WHERE set_code = :code")
                .param("code", setCode)
                .query((rs, _) -> setRow(rs)).optional();
    }

    /** Batch lookup of rule sets by code in bounded {@code IN} chunks. */
    public Map<String, SetRow> findSets(@Nullable Collection<String> setCodes) {
        Map<String, SetRow> out = new LinkedHashMap<>();
        if (setCodes == null || setCodes.isEmpty()) {
            return out;
        }
        for (List<String> chunk : InLists.chunks(setCodes)) {
            jdbc.sql("SELECT set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, "
                    + "draft_rev, state, version FROM work_rule_set WHERE set_code IN (:codes)")
                    .param("codes", chunk)
                    .query((rs, _) -> setRow(rs)).list()
                    .forEach(row -> out.put(row.setCode(), row));
        }
        return out;
    }

    public Optional<SetRow> findProjectSet(String projectId) {
        return jdbc.sql("SELECT set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, "
                + "draft_rev, state, version FROM work_rule_set WHERE kind = :kind AND project_id = :project")
                .param("kind", WorkRuleSetKind.PROJECT.token())
                .param("project", projectId)
                .query((rs, _) -> setRow(rs)).optional();
    }

    /** The own sets of these projects by project. */
    public Map<String, SetRow> projectSets(Collection<String> projectIds) {
        Map<String, SetRow> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(projectIds)) {
            jdbc.sql("SELECT set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, "
                    + "draft_rev, state, version FROM work_rule_set WHERE kind = :kind AND project_id IN (:projects)")
                    .param("kind", WorkRuleSetKind.PROJECT.token())
                    .param("projects", chunk)
                    .query((rs, _) -> setRow(rs)).list()
                    .forEach(row -> out.put(Objects.requireNonNull(row.projectId(), "projectId"), row));
        }
        return out;
    }

    public List<SetRow> listSets() {
        return jdbc.sql("SELECT set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, "
                + "draft_rev, state, version FROM work_rule_set ORDER BY set_code")
                .query((rs, _) -> setRow(rs)).list();
    }

    public List<SetRow> listSharedSets() {
        return jdbc.sql("SELECT set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, "
                + "draft_rev, state, version FROM work_rule_set WHERE kind = :kind ORDER BY set_code")
                .param("kind", WorkRuleSetKind.SHARED.token())
                .query((rs, _) -> setRow(rs)).list();
    }

    public List<SetRow> listAllProjectsSets() {
        return jdbc.sql("SELECT set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, "
                + "draft_rev, state, version FROM work_rule_set "
                + "WHERE kind = :kind AND all_projects = 1 AND state = :state ORDER BY set_code")
                .param("kind", WorkRuleSetKind.SHARED.token())
                .param("state", WorkRuleSetState.ACTIVE.token())
                .query((rs, _) -> setRow(rs)).list();
    }

    public List<LinkedSetRow> linkedSetsOfProject(String projectId) {
        return jdbc.sql("SELECT project_id, set_code, sort_order FROM work_rule_set_project "
                + "WHERE project_id = :project ORDER BY sort_order, set_code")
                .param("project", projectId)
                .query((rs, _) -> new LinkedSetRow(rs.getString("project_id"), rs.getString("set_code"),
                        rs.getInt("sort_order")))
                .list();
    }

    /** The links of these projects to shared sets, in no order that a caller may count on. */
    public List<LinkedSetRow> linkedSetsOfProjects(Collection<String> projectIds) {
        List<LinkedSetRow> out = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(projectIds)) {
            out.addAll(jdbc.sql("SELECT project_id, set_code, sort_order FROM work_rule_set_project "
                    + "WHERE project_id IN (:projects)")
                    .param("projects", chunk)
                    .query((rs, _) -> new LinkedSetRow(rs.getString("project_id"), rs.getString("set_code"),
                            rs.getInt("sort_order")))
                    .list());
        }
        return out;
    }

    public List<LinkedSetRow> linkedProjectsOfSet(String setCode) {
        return jdbc.sql("SELECT project_id, set_code, sort_order FROM work_rule_set_project "
                + "WHERE set_code = :code ORDER BY project_id")
                .param("code", setCode)
                .query((rs, _) -> new LinkedSetRow(rs.getString("project_id"), rs.getString("set_code"),
                        rs.getInt("sort_order")))
                .list();
    }

    /** Linked project counts per shared set code, grouped in bounded {@code IN} chunks. */
    public Map<String, Integer> linkedProjectCountsOfSets(@Nullable Collection<String> setCodes) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (setCodes == null || setCodes.isEmpty()) {
            return out;
        }
        for (List<String> chunk : InLists.chunks(setCodes)) {
            jdbc.sql("SELECT set_code, COUNT(*) AS n FROM work_rule_set_project "
                    + "WHERE set_code IN (:codes) GROUP BY set_code")
                    .param("codes", chunk)
                    .query((rs, _) -> Map.entry(rs.getString("set_code"), rs.getInt("n"))).list()
                    .forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        }
        return out;
    }

    public List<String> allProjectIds() {
        return jdbc.sql("SELECT id FROM project ORDER BY id").query((rs, _) -> rs.getString(1)).list();
    }

    public List<DraftRow> draftsOfSet(String setCode) {
        return jdbc.sql("SELECT rule_id, set_code, ref_rule_id, action, level, role, kind_code, adr_ref, "
                + "source_quote, overrides_rule_id, sort_order, title, body, phases, origin_author, "
                + "origin_proposal_id, version FROM work_rule_draft WHERE set_code = :code "
                + "ORDER BY sort_order, rule_id")
                .param("code", setCode)
                .query((rs, _) -> draftRow(rs)).list();
    }

    public Optional<DraftRow> findDraft(String ruleId) {
        return jdbc.sql("SELECT rule_id, set_code, ref_rule_id, action, level, role, kind_code, adr_ref, "
                + "source_quote, overrides_rule_id, sort_order, title, body, phases, origin_author, "
                + "origin_proposal_id, version FROM work_rule_draft WHERE rule_id = :id")
                .param("id", ruleId)
                .query((rs, _) -> draftRow(rs)).optional();
    }

    public Optional<RuleRow> findRule(String ruleId) {
        return jdbc.sql("SELECT rule_id, set_code, ver_no, state, version FROM work_rule WHERE rule_id = :id")
                .param("id", ruleId)
                .query((rs, _) -> ruleRow(rs)).optional();
    }

    /** Batch lookup of rules by ID in bounded {@code IN} chunks. */
    public Map<String, RuleRow> findRules(@Nullable Collection<String> ruleIds) {
        Map<String, RuleRow> out = new LinkedHashMap<>();
        if (ruleIds == null || ruleIds.isEmpty()) {
            return out;
        }
        for (List<String> chunk : InLists.chunks(ruleIds)) {
            jdbc.sql("SELECT rule_id, set_code, ver_no, state, version FROM work_rule WHERE rule_id IN (:ids)")
                    .param("ids", chunk)
                    .query((rs, _) -> ruleRow(rs)).list()
                    .forEach(row -> out.put(row.ruleId(), row));
        }
        return out;
    }

    /** Batch lookup of the current version ({@code work_rule.ver_no}) for each rule ID in bounded {@code IN} chunks. */
    public Map<String, RuleVerRow> findLatestRuleVers(@Nullable Collection<String> ruleIds) {
        Map<String, RuleVerRow> out = new LinkedHashMap<>();
        if (ruleIds == null || ruleIds.isEmpty()) {
            return out;
        }
        List<RawRuleVer> raw = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(ruleIds)) {
            raw.addAll(jdbc.sql("SELECT r.set_code, v.rule_id, v.ver_no, v.level, v.role, v.kind_code, "
                    + "v.adr_ref, v.source_quote, v.overrides_rule_id, v.sort_order, v.title, v.body, v.created_by, "
                    + "v.created_at FROM work_rule r JOIN work_rule_ver v ON v.rule_id = r.rule_id AND v.ver_no = r.ver_no "
                    + "WHERE r.rule_id IN (:ids)")
                    .param("ids", chunk)
                    .query((rs, _) -> rawRuleVer(rs)).list());
        }
        for (RuleVerRow row : attachPhases(raw)) {
            out.put(row.ruleId(), row);
        }
        return out;
    }

    public List<RuleRow> rulesOfSet(String setCode) {
        return jdbc.sql("SELECT rule_id, set_code, ver_no, state, version FROM work_rule "
                + "WHERE set_code = :code ORDER BY rule_id")
                .param("code", setCode)
                .query((rs, _) -> ruleRow(rs)).list();
    }

    public Optional<RuleVerRow> findRuleVer(String ruleId, long verNo) {
        List<RawRuleVer> raw = jdbc.sql("SELECT r.set_code, v.rule_id, v.ver_no, v.level, v.role, v.kind_code, "
                + "v.adr_ref, v.source_quote, v.overrides_rule_id, v.sort_order, v.title, v.body, v.created_by, "
                + "v.created_at FROM work_rule_ver v JOIN work_rule r ON r.rule_id = v.rule_id "
                + "WHERE v.rule_id = :id AND v.ver_no = :ver")
                .param("id", ruleId).param("ver", verNo)
                .query((rs, _) -> rawRuleVer(rs)).list();
        List<RuleVerRow> attached = attachPhases(raw);
        return attached.isEmpty() ? Optional.empty() : Optional.of(attached.getFirst());
    }

    public Optional<RuleVerRow> findLatestRuleVer(String ruleId) {
        List<RawRuleVer> raw = jdbc.sql("SELECT r.set_code, v.rule_id, v.ver_no, v.level, v.role, v.kind_code, "
                + "v.adr_ref, v.source_quote, v.overrides_rule_id, v.sort_order, v.title, v.body, v.created_by, "
                + "v.created_at FROM work_rule r JOIN work_rule_ver v ON v.rule_id = r.rule_id AND v.ver_no = r.ver_no "
                + "WHERE r.rule_id = :id")
                .param("id", ruleId)
                .query((rs, _) -> rawRuleVer(rs)).list();
        List<RuleVerRow> attached = attachPhases(raw);
        return attached.isEmpty() ? Optional.empty() : Optional.of(attached.getFirst());
    }

    public Optional<ProposalRow> findProposal(String proposalId) {
        return jdbc.sql("SELECT proposal_id, project_id, set_code, action, target_rule_id, base_ver_no, level, role, "
                + "kind_code, adr_ref, source_quote, overrides_rule_id, title, body, phases, reason, state, "
                + "proposed_by, proposed_at, decided_by, decided_at, decision_reason, version FROM work_rule_proposal "
                + "WHERE proposal_id = :id")
                .param("id", proposalId)
                .query((rs, _) -> proposalRow(rs)).optional();
    }

    public List<ProposalRow> proposalsOfSet(String setCode, @Nullable WorkRuleProposalState state) {
        if (state == null) {
            return jdbc.sql("SELECT proposal_id, project_id, set_code, action, target_rule_id, base_ver_no, level, "
                    + "role, kind_code, adr_ref, source_quote, overrides_rule_id, title, body, phases, reason, state, "
                    + "proposed_by, proposed_at, decided_by, decided_at, decision_reason, version "
                    + "FROM work_rule_proposal WHERE set_code = :code ORDER BY proposed_at DESC, proposal_id DESC")
                    .param("code", setCode)
                    .query((rs, _) -> proposalRow(rs)).list();
        }
        return jdbc.sql("SELECT proposal_id, project_id, set_code, action, target_rule_id, base_ver_no, level, role, "
                + "kind_code, adr_ref, source_quote, overrides_rule_id, title, body, phases, reason, state, "
                + "proposed_by, proposed_at, decided_by, decided_at, decision_reason, version FROM work_rule_proposal "
                + "WHERE set_code = :code AND state = :state ORDER BY proposed_at DESC, proposal_id DESC")
                .param("code", setCode).param("state", state.name())
                .query((rs, _) -> proposalRow(rs)).list();
    }

    public List<ProposalRow> proposalsOfProject(String projectId, @Nullable WorkRuleProposalState state) {
        if (state == null) {
            return jdbc.sql("SELECT proposal_id, project_id, set_code, action, target_rule_id, base_ver_no, level, "
                    + "role, kind_code, adr_ref, source_quote, overrides_rule_id, title, body, phases, reason, state, "
                    + "proposed_by, proposed_at, decided_by, decided_at, decision_reason, version "
                    + "FROM work_rule_proposal WHERE project_id = :project ORDER BY proposed_at DESC, proposal_id DESC")
                    .param("project", projectId)
                    .query((rs, _) -> proposalRow(rs)).list();
        }
        return jdbc.sql("SELECT proposal_id, project_id, set_code, action, target_rule_id, base_ver_no, level, role, "
                + "kind_code, adr_ref, source_quote, overrides_rule_id, title, body, phases, reason, state, "
                + "proposed_by, proposed_at, decided_by, decided_at, decision_reason, version FROM work_rule_proposal "
                + "WHERE project_id = :project AND state = :state ORDER BY proposed_at DESC, proposal_id DESC")
                .param("project", projectId).param("state", state.name())
                .query((rs, _) -> proposalRow(rs)).list();
    }

    public boolean hasAck(String projectId, String authorId, long revNo) {
        return jdbc.sql("SELECT COUNT(*) FROM work_rule_ack "
                + "WHERE project_id = :project AND author_id = :author AND rev_no = :rev")
                .param("project", projectId).param("author", authorId).param("rev", revNo)
                .query(Integer.class).single() > 0;
    }

    /**
     * For each project whose present revision holds a rule: how many authors with a live grant on the project at {@code now} have
     * not acknowledged that revision. A project without such an author is absent.
     */
    public Map<String, Integer> unackedAuthorCounts(Instant now) {
        Map<String, Integer> out = new LinkedHashMap<>();
        jdbc.sql("SELECT h.project_id, COUNT(DISTINCT g.author_id) AS authors FROM project_rules_head h "
                + "JOIN session_grant g ON g.project_id = h.project_id AND g.revoked_at IS NULL "
                + "AND (g.expires_at IS NULL OR g.expires_at > :now) "
                + "WHERE h.rev_no > 0 "
                + "AND EXISTS (SELECT 1 FROM project_rules_rev_set s "
                + "JOIN work_rule_rev_item i ON i.set_code = s.set_code AND i.rev_no = s.set_rev_no "
                + "WHERE s.project_id = h.project_id AND s.rev_no = h.rev_no) "
                + "AND NOT EXISTS (SELECT 1 FROM work_rule_ack a WHERE a.project_id = h.project_id "
                + "AND a.author_id = g.author_id AND a.rev_no = h.rev_no) "
                + "GROUP BY h.project_id")
                .param("now", UtcTime.toDb(now))
                .query((rs, _) -> Map.entry(rs.getString("project_id"), rs.getInt("authors"))).list()
                .forEach(count -> out.put(count.getKey(), count.getValue()));
        return out;
    }

    public Optional<AckRow> findAck(String projectId, String authorId, long revNo) {
        return jdbc.sql("SELECT project_id, author_id, rev_no, sha256, acked_at FROM work_rule_ack "
                + "WHERE project_id = :project AND author_id = :author AND rev_no = :rev")
                .param("project", projectId).param("author", authorId).param("rev", revNo)
                .query((rs, _) -> new AckRow(rs.getString("project_id"), rs.getString("author_id"),
                        rs.getLong("rev_no"), rs.getString("sha256"),
                        Objects.requireNonNull(UtcTime.read(rs, "acked_at"))))
                .optional();
    }

    public OptionalLong latestAckRev(String projectId, String authorId) {
        Optional<Long> max = jdbc.sql("SELECT MAX(rev_no) FROM work_rule_ack "
                + "WHERE project_id = :project AND author_id = :author")
                .param("project", projectId).param("author", authorId)
                .query(Long.class).optional();
        return max.map(OptionalLong::of).orElseGet(OptionalLong::empty);
    }

    public Map<String, Long> latestAckRevsForAuthor(@Nullable Collection<String> projectIds, String authorId) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (projectIds == null || projectIds.isEmpty()) {
            return out;
        }
        for (List<String> chunk : InLists.chunks(projectIds)) {
            jdbc.sql("SELECT project_id, MAX(rev_no) AS max_rev FROM work_rule_ack "
                    + "WHERE author_id = :author AND project_id IN (:projects) GROUP BY project_id")
                    .param("author", authorId).param("projects", chunk)
                    .query((rs, _) -> Map.entry(rs.getString("project_id"), rs.getLong("max_rev")))
                    .list()
                    .forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        }
        return out;
    }

    public List<AckRow> latestAcksOfProject(String projectId) {
        return jdbc.sql("SELECT a.project_id, a.author_id, a.rev_no, a.sha256, a.acked_at FROM work_rule_ack a "
                + "WHERE a.project_id = :project "
                + "AND a.rev_no = (SELECT MAX(b.rev_no) FROM work_rule_ack b "
                + "WHERE b.project_id = a.project_id AND b.author_id = a.author_id) "
                + "ORDER BY a.acked_at DESC, a.author_id")
                .param("project", projectId)
                .query((rs, _) -> new AckRow(rs.getString("project_id"), rs.getString("author_id"),
                        rs.getLong("rev_no"), rs.getString("sha256"),
                        Objects.requireNonNull(UtcTime.read(rs, "acked_at"))))
                .list();
    }

    public List<WaiverRow> waiversOfTarget(DeliverableTarget entity, String targetId) {
        return jdbc.sql("SELECT history_id, project_id, target_entity, target_id, to_state, rules_rev, "
                + "missing_rules, reason, waived_by, waived_at FROM work_rule_waiver "
                + "WHERE target_entity = :entity AND target_id = :target ORDER BY history_id DESC")
                .param("entity", entity.name()).param("target", targetId)
                .query((rs, _) -> waiverRow(rs)).list();
    }

    public Optional<WaiverRow> findWaiver(long historyId) {
        return jdbc.sql("SELECT history_id, project_id, target_entity, target_id, to_state, rules_rev, "
                + "missing_rules, reason, waived_by, waived_at FROM work_rule_waiver WHERE history_id = :id")
                .param("id", historyId)
                .query((rs, _) -> waiverRow(rs)).optional();
    }

    private record RawRuleVer(String setCode, String ruleId, long verNo, WorkRuleLevel level, WorkRuleRole role,
            String kindCode, @Nullable String adrRef, @Nullable String sourceQuote, @Nullable String overridesRuleId,
            int sortOrder, String title, String body, String createdBy, Instant createdAt) {
    }

    private List<RuleVerRow> attachPhases(List<RawRuleVer> raw) {
        if (raw.isEmpty()) {
            return List.of();
        }
        List<String> ruleIds = raw.stream().map(RawRuleVer::ruleId).distinct().toList();
        Map<String, List<WorkRulePhase>> byKey = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(ruleIds)) {
            jdbc.sql("SELECT rule_id, ver_no, phase FROM work_rule_ver_phase WHERE rule_id IN (:ids)")
                    .param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString("rule_id") + "#" + rs.getLong("ver_no"),
                            WorkRulePhase.valueOf(rs.getString("phase"))))
                    .list()
                    .forEach(entry -> byKey.computeIfAbsent(entry.getKey(), _ -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        List<RuleVerRow> out = new ArrayList<>(raw.size());
        for (RawRuleVer row : raw) {
            List<WorkRulePhase> phases = WorkRulePhase.canonicalRequired(
                    byKey.getOrDefault(row.ruleId() + "#" + row.verNo(), List.of()));
            out.add(new RuleVerRow(row.ruleId(), row.setCode(), row.verNo(), row.level(), row.role(), row.kindCode(),
                    row.adrRef(), row.sourceQuote(), row.overridesRuleId(), row.sortOrder(), phases, row.title(),
                    row.body(), row.createdBy(), row.createdAt()));
        }
        return out;
    }

    private static HeadRow headRow(ResultSet rs) throws SQLException {
        return new HeadRow(rs.getString("project_id"), rs.getLong("rev_no"), rs.getString("sha256"),
                rs.getLong("version"));
    }

    private static SetRow setRow(ResultSet rs) throws SQLException {
        return new SetRow(rs.getString("set_code"), WorkRuleSetKind.valueOf(rs.getString("kind")),
                rs.getString("project_id"), rs.getString("name"), rs.getInt("all_projects") != 0,
                rs.getLong("next_rule_no"), rs.getLong("next_proposal_no"), rs.getLong("draft_rev"),
                WorkRuleSetState.valueOf(rs.getString("state")), rs.getLong("version"));
    }

    private static RuleRow ruleRow(ResultSet rs) throws SQLException {
        return new RuleRow(rs.getString("rule_id"), rs.getString("set_code"), rs.getLong("ver_no"),
                WorkRuleSetState.valueOf(rs.getString("state")), rs.getLong("version"));
    }

    private static RawRuleVer rawRuleVer(ResultSet rs) throws SQLException {
        return new RawRuleVer(rs.getString("set_code"), rs.getString("rule_id"), rs.getLong("ver_no"),
                WorkRuleLevel.valueOf(rs.getString("level")), WorkRuleRole.valueOf(rs.getString("role")),
                rs.getString("kind_code"), rs.getString("adr_ref"), rs.getString("source_quote"),
                rs.getString("overrides_rule_id"), rs.getInt("sort_order"), rs.getString("title"),
                rs.getString("body"), rs.getString("created_by"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")));
    }

    private static SetRevRow setRevRow(ResultSet rs) throws SQLException {
        return new SetRevRow(rs.getString("set_code"), rs.getLong("rev_no"), rs.getString("sha256"),
                rs.getString("published_by"), Objects.requireNonNull(UtcTime.read(rs, "published_at")),
                rs.getString("reason"),
                rs.getInt("delegated") != 0);
    }

    private static DraftRow draftRow(ResultSet rs) throws SQLException {
        return new DraftRow(rs.getString("rule_id"), rs.getString("set_code"), rs.getString("ref_rule_id"),
                WorkRuleDraftAction.valueOf(rs.getString("action")),
                WorkRuleLevel.valueOf(rs.getString("level")), WorkRuleRole.valueOf(rs.getString("role")),
                rs.getString("kind_code"), rs.getString("adr_ref"), rs.getString("source_quote"),
                rs.getString("overrides_rule_id"), rs.getInt("sort_order"), rs.getString("title"),
                rs.getString("body"), WorkRulePhase.decode(rs.getString("phases")),
                rs.getString("origin_author"), rs.getString("origin_proposal_id"), rs.getLong("version"));
    }

    private static ProposalRow proposalRow(ResultSet rs) throws SQLException {
        String levelText = rs.getString("level");
        String roleText = rs.getString("role");
        String phasesText = rs.getString("phases");
        Long baseVer = rs.getObject("base_ver_no") == null ? null : rs.getLong("base_ver_no");
        return new ProposalRow(rs.getString("proposal_id"), rs.getString("project_id"), rs.getString("set_code"),
                WorkRuleDraftAction.valueOf(rs.getString("action")), rs.getString("target_rule_id"), baseVer,
                levelText == null ? null : WorkRuleLevel.valueOf(levelText),
                roleText == null ? null : WorkRuleRole.valueOf(roleText),
                rs.getString("kind_code"), rs.getString("adr_ref"), rs.getString("source_quote"),
                rs.getString("overrides_rule_id"), rs.getString("title"), rs.getString("body"),
                phasesText == null ? List.of() : WorkRulePhase.decode(phasesText),
                rs.getString("reason"), WorkRuleProposalState.valueOf(rs.getString("state")),
                rs.getString("proposed_by"), Objects.requireNonNull(UtcTime.read(rs, "proposed_at")),
                rs.getString("decided_by"),
                UtcTime.read(rs, "decided_at"), rs.getString("decision_reason"), rs.getLong("version"));
    }

    private static WaiverRow waiverRow(ResultSet rs) throws SQLException {
        return new WaiverRow(rs.getLong("history_id"), rs.getString("project_id"),
                DeliverableTarget.valueOf(rs.getString("target_entity")), rs.getString("target_id"),
                rs.getString("to_state"), rs.getLong("rules_rev"), rs.getString("missing_rules"),
                rs.getString("reason"), rs.getString("waived_by"),
                Objects.requireNonNull(UtcTime.read(rs, "waived_at")));
    }
}
