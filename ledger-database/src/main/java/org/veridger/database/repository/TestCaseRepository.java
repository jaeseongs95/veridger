// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.MilestoneCaseView;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.validation.HasVisibleText;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.FilterValues;

/**
 * Project-owned catalog of test cases ({@code test_case}), their multi-milestone linkage ({@code test_case_milestone}),
 * and rename aliases ({@code test_case_alias}). Like every repository it joins the caller's transaction and opens none;
 * write callers hold the project row lock so per-project operations serialize cleanly.
 */
@Repository
@Validated
@RequiredArgsConstructor
public class TestCaseRepository {

    /** One test case of a project's catalog. */
    public record Case(String id, String projectId, @HasVisibleText String kindCode, @Positive long kindSeq,
            @Positive long caseNo, @HasVisibleText String title, @Nullable String summary,
            @HasVisibleText(multiLine = true) String purpose,
            @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable TestCasePriority priority, @Nullable String testRef, @Nullable String testRefHash,
            @HasVisibleText String testRefKey, @Nullable String framework, @Nullable String sourcePath, @Nullable String priorId,
            TestCaseState state, @PositiveOrZero long version, String createdBy, Instant createdAt,
            String updatedBy, Instant updatedAt) implements SelfConsistent {

        @Override
        public List<ValidationIssue> inconsistencies() {
            return new Inconsistencies()
                    .when((testRef == null) != (testRefHash == null), "test_ref_hash", ValidationReason.REQUIRED_WHEN_SET, "test_ref")
                    .list();
        }
    }

    /** A case's membership in a milestone. */
    public record MilestoneLink(String projectId, String caseId, String milestoneId, boolean disabled,
            @PositiveOrZero long linkedSeq, String linkedBy, Instant linkedAt) {
    }

    /** What the rules of a test scope see of a case beside its tags ({@link TestTagRepository}). */
    public record ScopeCandidate(String id, String kindCode) {
    }

    /** Projection of a milestone linked to one case. */
    public record CaseMilestone(String milestoneId, boolean disabled, long linkedSeq, String linkedBy,
            Instant linkedAt) {
    }

    /** A rename that a manifest declared: the old case now answers as the new one. */
    public record Alias(String oldCaseId, String newCaseId) {
    }

    /** A recorded rename with actor and timestamp. */
    public record CaseAlias(String oldCaseId, String newCaseId, String recordedBy, Instant recordedAt) {
    }

    /**
     * An active, enabled case of a milestone with its latest outcome since it was linked (null: not run since), and whether that
     * outcome is a pass on a retry, which the unstable window decides about.
     */
    public record CaseCandidate(String caseId, String kindCode, String title, @Nullable TestOutcome outcome, boolean flaky) {
    }

    /**
     * What a page of the catalog holds: the cases that match every part that is given. {@code specId} is a specification the case
     * checks, {@code tagCode} a tag it carries, {@code withoutTest} keeps the cases that no test checks, {@code contains} is a
     * text in the id, the title, the
     * summary or the purpose, whatever its case; {@code unlinked} keeps the cases that no record links. A part that lists several
     * values matches a case with any of them; an empty list is not given.
     */
    public record CaseFilter(@Nullable String milestoneId, List<String> kindCodes, List<TestCaseState> states,
            List<TestCasePriority> priorities, @Nullable String specId, List<String> tagCodes,
            boolean withoutTest, @Nullable String contains, boolean unlinked) {

        /** Every case of the project. */
        public static final CaseFilter ALL = new CaseFilter(null, List.of(), List.of(), List.of(), null, List.of(), false, null,
                false);

        public CaseFilter {
            kindCodes = FilterValues.sorted(kindCodes);
            states = FilterValues.sorted(states);
            priorities = FilterValues.sorted(priorities);
            tagCodes = FilterValues.sorted(tagCodes);
        }

        /** The text of the key of a cursor. */
        @Override
        public String toString() {
            return FilterValues.key("CaseFilter", "milestoneId", milestoneId, "kindCode", FilterValues.shown(kindCodes),
                    "state", FilterValues.shown(states), "priority", FilterValues.shown(priorities), "specId", specId,
                    "tagCode", FilterValues.shown(tagCodes), "withoutTest", withoutTest, "contains", contains,
                    "unlinked", unlinked);
        }
    }

    static final String CASE_COLUMNS = "id, project_id, kind_code, kind_seq, case_no, title, summary, purpose, preconditions, "
            + "inputs, steps, expected_result, postconditions, environment, priority, test_ref, test_ref_hash, "
            + "test_ref_key, framework, source_path, prior_id, state, version, created_by, created_at, "
            + "updated_by, updated_at";

    private static final String TC_CASE_COLUMNS = "tc.id, tc.project_id, tc.kind_code, tc.kind_seq, tc.case_no, "
            + "tc.title, tc.summary, tc.purpose, tc.preconditions, tc.inputs, tc.steps, tc.expected_result, tc.postconditions, "
            + "tc.environment, tc.priority, tc.test_ref, tc.test_ref_hash, tc.test_ref_key, tc.framework, "
            + "tc.source_path, tc.prior_id, tc.state, tc.version, tc.created_by, tc.created_at, "
            + "tc.updated_by, tc.updated_at";

    private static final String UPDATE_CASE = "UPDATE test_case SET title = :title, summary = :summary, purpose = :purpose, "
            + "preconditions = :preconditions, inputs = :inputs, steps = :steps, expected_result = :expectedResult, "
            + "postconditions = :postconditions, environment = :environment, priority = :priority, "
            + "test_ref = :testRef, test_ref_hash = :testRefHash, test_ref_key = :testRefKey, framework = :framework, "
            + "source_path = :sourcePath, state = :state, updated_by = :updatedBy, "
            + "updated_at = :updatedAt, version = version + 1 "
            + "WHERE id = :id AND CASE WHEN project_id = :project THEN version END = :expected";

    private static final int BATCH = 1000;

    /** Locks the rows of these cases one after the other, in the order given, without altering them. */
    public void pinRows(Collection<String> ids) {
        ids.forEach(id -> jdbc.sql("UPDATE test_case SET version = version WHERE id = :id").param("id", id).update());
    }

    /**
     * The enabled links of a milestone, each with what the rules of a test scope see of its case when the case is active: the links
     * are read and then only their cases, each by its id. The case is read by a scalar subquery and not by a join: to weigh a join
     * of the two tables the planner reads both ends of the case ids, which are rows that no link names. The project of the case is
     * not named: the id is the primary key, and with the project the planner may read every case of a project whose rows the
     * statistics do not know yet. A condition on the case goes between the two parts.
     */
    private static final String CANDIDATE_CASE = "SELECT m.case_id, (SELECT c.kind_code FROM test_case c "
            + "WHERE c.id = m.case_id AND c.state = :activeState";
    private static final String CANDIDATE_LINKS = ") FROM test_case_milestone m "
            + "WHERE m.project_id = :project AND m.milestone_id = :milestone AND m.disabled_flag = 0";

    private static final List<String> ALIAS_COLUMNS = List.of("project_id", "old_case_id", "new_case_id", "recorded_by",
            "recorded_at");

    /** The primary key of {@code test_case_alias}, its only unique key. */
    private static final List<String> ALIAS_KEY = List.of("project_id", "old_case_id");

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final NamedParameterJdbcOperations namedBatch;
    private final SqlBuilder sqlBuilder;

    // ---- catalog reads

    /** Cases of a project matched by their normalized {@code test_ref} SHA-256 hash (looked up in chunks). */
    public Map<String, Case> casesByRefHash(String project, Collection<String> hashes) {
        Map<String, Case> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(hashes)) {
            jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE project_id = :project AND test_ref_hash IN (:hashes)")
                    .param("project", project).param("hashes", chunk).query((rs, _) -> caseRow(rs)).list()
                    .forEach(c -> {
                        String refHash = c.testRefHash();
                        if (refHash != null) {
                            out.put(refHash, c);
                        }
                    });
        }
        return out;
    }

    /** One case of a project by {@code test_ref_hash}. */
    public Optional<Case> findByRefHash(String project, @Nullable String refHash) {
        if (refHash == null) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE project_id = :project AND test_ref_hash = :hash")
                .param("project", project).param("hash", refHash).query((rs, _) -> caseRow(rs)).optional();
    }

    /** Cases by global id (looked up in chunks). */
    public Map<String, Case> cases(Collection<String> ids) {
        Map<String, Case> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE id IN (:ids)").param("ids", chunk)
                    .query((rs, _) -> caseRow(rs)).list().forEach(c -> out.put(c.id(), c));
        }
        return out;
    }

    /**
     * The state of each case of a project among {@code ids}, by id, for a caller that asks nothing else of a case: a case of
     * another project is left out like an unknown one.
     */
    public Map<String, TestCaseState> states(String project, Collection<String> ids) {
        Map<String, TestCaseState> out = new LinkedHashMap<>();
        List<List<String>> chunks = InLists.chunks(ids);
        if (chunks.size() > 1) {
            // more than one chunk of ids: the cases of the project are read once and the asked ones kept
            Set<String> asked = new HashSet<>(ids);
            jdbc.sql("SELECT id, state FROM test_case WHERE project_id = :project").param("project", project)
                    .query(rs -> {
                        if (asked.contains(rs.getString("id"))) {
                            out.put(rs.getString("id"), TestCaseState.valueOf(rs.getString("state")));
                        }
                    });
            return out;
        }
        for (List<String> chunk : chunks) {
            jdbc.sql("SELECT id, project_id, state FROM test_case WHERE id IN (:ids)").param("ids", chunk)
                    .query(rs -> {
                        if (Objects.equals(rs.getString("project_id"), project)) {
                            out.put(rs.getString("id"), TestCaseState.valueOf(rs.getString("state")));
                        }
                    });
        }
        return out;
    }

    /**
     * The title of each case of a project among {@code ids}, by id, without the long texts of a case: a case of another project is
     * left out like an unknown one.
     */
    public Map<String, String> titlesOfProject(String project, Collection<String> ids) {
        Map<String, String> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("SELECT id, project_id, title FROM test_case WHERE id IN (:ids)").param("ids", chunk)
                    .query(rs -> {
                        if (Objects.equals(rs.getString("project_id"), project)) {
                            out.put(rs.getString("id"), rs.getString("title"));
                        }
                    });
        }
        return out;
    }

    /** The kind codes that a project has numbered cases in. */
    public List<String> kindsOfProject(String project) {
        return jdbc.sql("SELECT kind_code FROM test_case_seq WHERE project_id = :project").param("project", project)
                .query((rs, _) -> rs.getString(1)).list();
    }

    /**
     * The cases of a project among {@code ids}, by id (looked up in chunks): a case of another project is left out like an unknown
     * one. They are read by their primary key alone, as {@link #findCase(String, String)} reads one.
     */
    public Map<String, Case> casesOfProject(String project, Collection<String> ids) {
        Map<String, Case> out = cases(ids);
        out.values().removeIf(found -> !Objects.equals(found.projectId(), project));
        return out;
    }

    /**
     * One case of a project by id; a case of another project is not found. It is read by its primary key alone: with the project in
     * the condition a planner without statistics may choose an index of the project and read all its cases.
     */
    public Optional<Case> findCase(String project, String id) {
        return findCase(id).filter(found -> Objects.equals(found.projectId(), project));
    }

    /** One case by its global id. */
    public Optional<Case> findCase(String id) {
        return jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE id = :id").param("id", id)
                .query((rs, _) -> caseRow(rs)).optional();
    }

    /** One case by its pre-v17 prior id (used for 302 redirects and combined history queries). */
    public Optional<Case> findByPriorId(String priorId) {
        return jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE prior_id = :prior").param("prior", priorId)
                .query((rs, _) -> caseRow(rs)).optional();
    }

    /** The cases of a project that {@code filter} matches, in case-number order after {@code afterNo}, at most {@code limit}. */
    public List<Case> casePage(String project, CaseFilter filter, long afterNo, int limit) {
        Map<String, Object> params = new HashMap<>();
        String sql = "SELECT " + TC_CASE_COLUMNS + matching(filter, params) + " AND tc.case_no > :after ORDER BY tc.case_no";
        return jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count")).params(params)
                .param("project", project).param("after", afterNo).param("row_count", limit)
                .query((rs, _) -> caseRow(rs)).list();
    }

    /** How many cases {@link #casePage} has for a project in all, with the same filter. */
    public long caseCount(String project, CaseFilter filter) {
        Map<String, Object> params = new HashMap<>();
        String sql = "SELECT COUNT(*)" + matching(filter, params);
        return jdbc.sql(sql).params(params).param("project", project).query(Long.class).single();
    }

    /** The cases of the project {@code :project} that {@code filter} matches, from {@code FROM} on; fills {@code params}. */
    private static String matching(CaseFilter filter, Map<String, Object> params) {
        StringBuilder sql = new StringBuilder(" FROM test_case tc");
        if (filter.milestoneId() != null) {
            sql.append(" JOIN test_case_milestone tcm ON tcm.project_id = tc.project_id AND tcm.case_id = tc.id"
                    + " AND tcm.milestone_id = :milestone");
            params.put("milestone", filter.milestoneId());
        }
        // one tag is read from the index of the tags; several would repeat a case that carries two of them
        if (filter.tagCodes().size() == 1) {
            sql.append(" JOIN test_case_tag tct ON tct.project_id = tc.project_id AND tct.case_id = tc.id"
                    + " AND tct.tag_code IN (:tags)");
            params.put("tags", filter.tagCodes());
        }
        sql.append(" WHERE tc.project_id = :project");
        if (filter.tagCodes().size() > 1) {
            sql.append(" AND EXISTS (SELECT 1 FROM test_case_tag tct WHERE tct.project_id = tc.project_id"
                    + " AND tct.case_id = tc.id AND tct.tag_code IN (:tags))");
            params.put("tags", filter.tagCodes());
        }
        if (filter.specId() != null) {
            // a case may check several items of one specification, so a join would repeat it
            sql.append(" AND EXISTS (SELECT 1 FROM test_link tl WHERE tl.owner_entity = 'SPEC' AND tl.owner_id = :spec"
                    + " AND tl.project_id = tc.project_id AND tl.pattern_kind = 'CASE' AND tl.pattern = tc.id)");
            params.put("spec", filter.specId());
        }
        if (!filter.kindCodes().isEmpty()) {
            sql.append(" AND tc.kind_code IN (:kinds)");
            params.put("kinds", filter.kindCodes());
        }
        if (!filter.states().isEmpty()) {
            sql.append(" AND tc.state IN (:states)");
            params.put("states", filter.states().stream().map(TestCaseState::token).toList());
        }
        if (!filter.priorities().isEmpty()) {
            sql.append(" AND tc.priority IN (:priorities)");
            params.put("priorities", filter.priorities().stream().map(TestCasePriority::token).toList());
        }
        if (filter.withoutTest()) {
            sql.append(" AND NOT EXISTS (SELECT 1 FROM test_case_test t WHERE t.project_id = tc.project_id"
                    + " AND t.case_id = tc.id)");
        }
        if (filter.unlinked()) {
            // a case that no record names and that no rule of an issue or a task picks
            sql.append(" AND NOT EXISTS (SELECT 1 FROM test_link tl WHERE tl.project_id = tc.project_id"
                    + " AND tl.pattern_kind = 'CASE' AND tl.link_mode = 'INCLUDE' AND tl.pattern = tc.id)"
                    + " AND NOT EXISTS (SELECT 1 FROM test_scope_member m WHERE m.project_id = tc.project_id"
                    + " AND m.case_id = tc.id)");
        }
        if (filter.contains() != null) {
            sql.append(" AND (LOWER(tc.id) LIKE LOWER(:contains) ESCAPE '\\'"
                    + " OR LOWER(tc.title) LIKE LOWER(:contains) ESCAPE '\\'"
                    + " OR LOWER(tc.summary) LIKE LOWER(:contains) ESCAPE '\\'"
                    + " OR LOWER(tc.purpose) LIKE LOWER(:contains) ESCAPE '\\')");
            params.put("contains", LikePattern.contains(filter.contains()));
        }
        return sql.toString();
    }

    /** How many active cases of a project a milestone does not link yet: what linking every active case would add. */
    public long countActiveUnlinked(String project, String milestoneId) {
        return jdbc.sql("SELECT COUNT(*) FROM test_case c WHERE c.project_id = :project AND c.state = :activeState "
                + "AND NOT EXISTS (SELECT 1 FROM test_case_milestone m WHERE m.project_id = c.project_id "
                + "AND m.case_id = c.id AND m.milestone_id = :milestone)")
                .param("project", project).param("milestone", milestoneId)
                .param("activeState", TestCaseState.ACTIVE.token()).query(Long.class).single();
    }

    /**
     * For each other milestone of a project, how many of its active, enabled cases {@code milestoneId} does not link yet: what
     * bringing them in would add. A milestone that would add none is left out.
     */
    public Map<String, Long> countsToCarryOver(String project, String milestoneId) {
        Map<String, Long> out = new HashMap<>();
        jdbc.sql("SELECT s.milestone_id, COUNT(*) FROM test_case_milestone s "
                + "JOIN test_case c ON c.project_id = s.project_id AND c.id = s.case_id "
                + "WHERE s.project_id = :project AND s.milestone_id <> :milestone AND s.disabled_flag = 0 "
                + "AND c.state = :activeState AND NOT EXISTS (SELECT 1 FROM test_case_milestone t "
                + "WHERE t.project_id = s.project_id AND t.case_id = s.case_id AND t.milestone_id = :milestone) "
                + "GROUP BY s.milestone_id")
                .param("project", project).param("milestone", milestoneId)
                .param("activeState", TestCaseState.ACTIVE.token())
                .query((RowCallbackHandler) rs -> out.put(rs.getString(1), rs.getLong(2)));
        return out;
    }

    /** All active cases of a project in case-number order (used for bulk link to a milestone). */
    public List<Case> activeCasesOfProject(String project) {
        return jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE project_id = :project AND state = :activeState "
                + "ORDER BY case_no")
                .param("project", project).param("activeState", TestCaseState.ACTIVE.token())
                .query((rs, _) -> caseRow(rs)).list();
    }

    // ---- catalog writes

    /**
     * Adds new test cases to the catalog, {@value #BATCH} rows per batch. A large addition refreshes the planner statistics
     * of the table ({@link PlannerStatistics}), as the reads of the same transaction choose their plans by them.
     */
    public void insertCases(List<@Valid Case> cases) {
        String sql = "INSERT INTO test_case (" + CASE_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                + "?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        batchJdbc.batchUpdate(sql, cases, BATCH, (ps, c) -> {
            ps.setString(1, c.id());
            ps.setString(2, c.projectId());
            ps.setString(3, c.kindCode());
            ps.setLong(4, c.kindSeq());
            ps.setLong(5, c.caseNo());
            ps.setString(6, c.title());
            ps.setString(7, c.summary());
            ps.setString(8, c.purpose());
            ps.setString(9, c.preconditions());
            ps.setString(10, c.inputs());
            ps.setString(11, c.steps());
            ps.setString(12, c.expectedResult());
            ps.setString(13, c.postconditions());
            ps.setString(14, c.environment());
            TestCasePriority priority = c.priority();
            ps.setString(15, priority == null ? null : priority.token());
            ps.setString(16, c.testRef());
            ps.setString(17, c.testRefHash());
            ps.setString(18, c.testRefKey());
            ps.setString(19, c.framework());
            ps.setString(20, c.sourcePath());
            ps.setString(21, c.priorId());
            ps.setString(22, c.state().token());
            ps.setLong(23, c.version());
            ps.setString(24, c.createdBy());
            ps.setObject(25, UtcTime.toDb(c.createdAt()));
            ps.setString(26, c.updatedBy());
            ps.setObject(27, UtcTime.toDb(c.updatedAt()));
        });
        PlannerStatistics.refreshAfter(jdbc, PlannerStatistics.Table.TEST_CASE, cases.size());
    }

    /**
     * Optimistically updates mutable fields of a test case; returns false when its project has no such case at that version. The
     * row is looked up by its id alone and the project is a condition on its version: as a condition of its own, the project
     * makes the planner read all the cases of the project for each update while the table has no statistics of them.
     */
    public boolean updateCase(@Valid Case updated, long expectedVersion) {
        return jdbc.sql(UPDATE_CASE).paramSource(updateValues(updated, expectedVersion)).update() == 1;
    }

    /**
     * As {@link #updateCase} for many cases, sent {@value #BATCH} per batch: each has the version that follows the one it was read
     * at. Returns the cases that its project does not have at that version.
     */
    public List<Case> updateCases(List<@Valid Case> updated) {
        List<Case> missed = new ArrayList<>();
        for (int from = 0; from < updated.size(); from += BATCH) {
            List<Case> batch = updated.subList(from, Math.min(from + BATCH, updated.size()));
            int[] rows = namedBatch.batchUpdate(UPDATE_CASE, batch.stream()
                    .map(c -> updateValues(c, c.version() - 1L)).toArray(MapSqlParameterSource[]::new));
            List<Case> uncounted = new ArrayList<>();
            for (int i = 0; i < rows.length; i++) {
                if (rows[i] == Statement.SUCCESS_NO_INFO) {
                    uncounted.add(batch.get(i));
                } else if (rows[i] != 1) {
                    missed.add(batch.get(i));
                }
            }
            missed.addAll(notStored(uncounted));
        }
        return missed;
    }

    /**
     * For updates that ran without a count, which JDBC allows a driver ({@code Statement.SUCCESS_NO_INFO}): the cases whose row
     * is not the one that was written, so the update matched none.
     */
    private List<Case> notStored(List<Case> written) {
        if (written.isEmpty()) {
            return List.of();
        }
        Map<String, Case> stored = cases(ids(written));
        return written.stream().filter(c -> !isStored(c, stored.get(c.id()))).toList();
    }

    private static boolean isStored(Case written, @Nullable Case stored) {
        return stored != null && stored.version() == written.version() && stored.state() == written.state()
                && Objects.equals(stored.testRefKey(), written.testRefKey())
                && Objects.equals(stored.updatedBy(), written.updatedBy())
                && Objects.equals(UtcTime.toDb(stored.updatedAt()), UtcTime.toDb(written.updatedAt()));
    }

    private static MapSqlParameterSource updateValues(Case updated, long expectedVersion) {
        TestCasePriority priority = updated.priority();
        return new MapSqlParameterSource("title", updated.title())
                .addValue("summary", updated.summary(), Types.VARCHAR)
                .addValue("purpose", updated.purpose())
                .addValue("preconditions", updated.preconditions(), Types.VARCHAR)
                .addValue("inputs", updated.inputs(), Types.VARCHAR)
                .addValue("steps", updated.steps(), Types.VARCHAR)
                .addValue("expectedResult", updated.expectedResult(), Types.VARCHAR)
                .addValue("postconditions", updated.postconditions(), Types.VARCHAR)
                .addValue("environment", updated.environment(), Types.VARCHAR)
                .addValue("priority", priority == null ? null : priority.token(), Types.VARCHAR)
                .addValue("testRef", updated.testRef(), Types.VARCHAR)
                .addValue("testRefHash", updated.testRefHash(), Types.VARCHAR)
                .addValue("testRefKey", updated.testRefKey())
                .addValue("framework", updated.framework(), Types.VARCHAR)
                .addValue("sourcePath", updated.sourcePath(), Types.VARCHAR)
                .addValue("state", updated.state().token())
                .addValue("updatedBy", updated.updatedBy())
                .addValue("updatedAt", UtcTime.toDb(updated.updatedAt()))
                .addValue("id", updated.id())
                .addValue("project", updated.projectId())
                .addValue("expected", expectedVersion);
    }

    // ---- milestone links

    /** All links of a milestone keyed by {@code case_id}, ordered by {@code case_id}. */
    public Map<String, MilestoneLink> milestoneLinks(String project, String milestoneId) {
        Map<String, MilestoneLink> out = new LinkedHashMap<>();
        jdbc.sql("SELECT project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, linked_at "
                + "FROM test_case_milestone WHERE project_id = :project AND milestone_id = :milestone ORDER BY case_id")
                .param("project", project).param("milestone", milestoneId).query((rs, _) -> linkRow(rs)).list()
                .forEach(l -> out.put(l.caseId(), l));
        return out;
    }

    /** Links of a milestone among the given {@code caseIds}, keyed by {@code case_id}. */
    public Map<String, MilestoneLink> milestoneLinksAmong(String project, String milestoneId,
            Collection<String> caseIds) {
        Map<String, MilestoneLink> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            jdbc.sql("SELECT project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, linked_at "
                    + "FROM test_case_milestone WHERE project_id = :project AND milestone_id = :milestone "
                    + "AND case_id IN (:ids)")
                    .param("project", project).param("milestone", milestoneId).param("ids", chunk)
                    .query((rs, _) -> linkRow(rs)).list().forEach(l -> out.put(l.caseId(), l));
        }
        return out;
    }

    /** The links of the given cases in any of {@code milestoneIds}. */
    public List<MilestoneLink> milestoneLinksAmong(String project, Collection<String> milestoneIds, Collection<String> caseIds) {
        List<MilestoneLink> out = new ArrayList<>();
        List<List<String>> chunks = InLists.chunks(caseIds, 2);
        for (List<String> milestones : InLists.chunks(milestoneIds, 2)) {
            if (chunks.size() > 1) {
                // more than one chunk of ids: the links of the milestones are read once and those of the asked cases kept
                Set<String> asked = new HashSet<>(caseIds);
                jdbc.sql("SELECT project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, linked_at "
                        + "FROM test_case_milestone WHERE project_id = :project AND milestone_id IN (:milestones)")
                        .param("project", project).param("milestones", milestones)
                        .query((rs, _) -> linkRow(rs)).list().stream()
                        .filter(l -> asked.contains(l.caseId())).forEach(out::add);
                continue;
            }
            for (List<String> chunk : chunks) {
                out.addAll(jdbc.sql("SELECT project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, linked_at "
                        + "FROM test_case_milestone WHERE project_id = :project AND milestone_id IN (:milestones) "
                        + "AND case_id IN (:ids)")
                        .param("project", project).param("milestones", milestones).param("ids", chunk)
                        .query((rs, _) -> linkRow(rs)).list());
            }
        }
        return out;
    }

    /** One link of {@code (project, caseId, milestoneId)}, if present. */
    public Optional<MilestoneLink> findMilestoneLink(String project, String caseId, String milestoneId) {
        return jdbc.sql("SELECT project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, linked_at "
                + "FROM test_case_milestone WHERE project_id = :project AND case_id = :case AND milestone_id = :milestone")
                .param("project", project).param("case", caseId).param("milestone", milestoneId)
                .query((rs, _) -> linkRow(rs)).optional();
    }

    /**
     * Active, enabled test cases linked to a milestone, ordered by {@code case_id}.
     *
     * <p>Read in two steps, the links and then their cases by id, and not as a join of the two tables: a sync reads the cases in
     * the transaction that has just inserted them, and the planner has no statistics of those rows yet. It takes them for a few
     * rows, and a join on the project and the id then compares every link with every case.
     */
    public List<Case> enabledCasesOfMilestone(String project, String milestoneId) {
        List<String> linkedIds = jdbc.sql("SELECT case_id FROM test_case_milestone "
                + "WHERE project_id = :project AND milestone_id = :milestone AND disabled_flag = 0 ORDER BY case_id")
                .param("project", project).param("milestone", milestoneId).query((rs, _) -> rs.getString(1)).list();
        if (linkedIds.isEmpty()) {
            return List.of();
        }
        // the linked ids come in case_id order and each chunk is read in id order, so the chunks follow one another
        return InLists.read(linkedIds, chunk -> jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case "
                + "WHERE project_id = :project AND id IN (:ids) AND state = :activeState ORDER BY id")
                .param("project", project).param("ids", chunk)
                .param("activeState", TestCaseState.ACTIVE.token()).query((rs, _) -> caseRow(rs)).list());
    }

    /**
     * The cases of {@link #enabledCasesOfMilestone}, in the order of their ids, with only what the rules of a test scope see of them.
     *
     * <p>One statement reads both, so the links and the cases are of one moment, whatever another transaction commits in between.
     * It reads the cases of the links and no other case of the project.
     */
    public List<ScopeCandidate> scopeCandidatesOfMilestone(String project, String milestoneId) {
        return candidates(jdbc.sql(CANDIDATE_CASE + CANDIDATE_LINKS), project, milestoneId);
    }

    /**
     * Those of {@link #scopeCandidatesOfMilestone} that a rule of a test scope may match: the one case of a CASE rule and the
     * cases of the kind of a KIND rule. For a TAG rule the cases that carry the tag are read first, and then only their links and
     * themselves by id; the caller holds the row of the project, so the tags do not change in between.
     */
    public List<ScopeCandidate> scopeCandidatesOfRule(String project, String milestoneId, TestPatternKind kind,
            String pattern) {
        return switch (kind) {
            case CASE -> candidatesAmong(project, milestoneId, List.of(pattern));
            case KIND -> candidates(jdbc.sql(CANDIDATE_CASE + " AND c.kind_code = :pattern" + CANDIDATE_LINKS)
                    .param("pattern", pattern), project, milestoneId);
            case TAG -> InLists.chunks(jdbc.sql("SELECT case_id FROM test_case_tag WHERE project_id = :project "
                    + "AND tag_code = :pattern ORDER BY case_id").param("project", project).param("pattern", pattern)
                    .query((rs, _) -> rs.getString(1)).list(), 2).stream()
                    .flatMap(chunk -> candidatesAmong(project, milestoneId, chunk).stream()).toList();
        };
    }

    /** Those of {@link #scopeCandidatesOfMilestone} that are among {@code ids}. */
    public List<ScopeCandidate> scopeCandidatesAmong(String project, String milestoneId, Collection<String> ids) {
        return InLists.chunks(ids).stream().flatMap(chunk -> candidatesAmong(project, milestoneId, chunk).stream()).toList();
    }

    private List<ScopeCandidate> candidatesAmong(String project, String milestoneId, List<String> ids) {
        return candidates(jdbc.sql(CANDIDATE_CASE + CANDIDATE_LINKS + " AND m.case_id IN (:ids)").param("ids", ids),
                project, milestoneId);
    }

    private static List<ScopeCandidate> candidates(JdbcClient.StatementSpec sql, String project, String milestoneId) {
        return sql.param("project", project).param("milestone", milestoneId).param("activeState", TestCaseState.ACTIVE.token())
                .query((rs, _) -> {
                    String id = rs.getString(1);
                    String kind = rs.getString(2);
                    // no kind: the case of the link is not one that the condition on the case takes
                    return kind == null ? Optional.<ScopeCandidate>empty() : Optional.of(new ScopeCandidate(id, kind));
                }).list().stream().flatMap(Optional::stream)
                .sorted(Comparator.comparing(ScopeCandidate::id)).toList();
    }

    /** Milestones linked to one case, ordered by {@code milestone_id}. */
    public List<CaseMilestone> caseMilestones(String project, String caseId) {
        return jdbc.sql("SELECT milestone_id, disabled_flag, linked_seq, linked_by, linked_at "
                + "FROM test_case_milestone WHERE project_id = :project AND case_id = :case ORDER BY milestone_id")
                .param("project", project).param("case", caseId)
                .query((rs, _) -> new CaseMilestone(rs.getString(1), rs.getInt(2) == 1, rs.getLong(3),
                        rs.getString(4), Objects.requireNonNull(UtcTime.read(rs, "linked_at"))))
                .list();
    }

    /** Batch lookup of linked milestones for a page of cases, keyed by {@code case_id}. */
    public Map<String, List<CaseMilestone>> milestonesByCases(String project, Collection<String> caseIds) {
        Map<String, List<CaseMilestone>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            jdbc.sql("SELECT case_id, milestone_id, disabled_flag, linked_seq, linked_by, linked_at "
                    + "FROM test_case_milestone WHERE project_id = :project AND case_id IN (:ids) "
                    + "ORDER BY case_id, milestone_id")
                    .param("project", project).param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), new CaseMilestone(rs.getString(2), rs.getInt(3) == 1,
                            rs.getLong(4), rs.getString(5), Objects.requireNonNull(UtcTime.read(rs, "linked_at")))))
                    .list().forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new ArrayList<>()).add(e.getValue()));
        }
        return out;
    }

    /** Inserts new case-milestone links in batches; a large insertion refreshes the planner statistics of the table. */
    public void linkCases(List<@Valid MilestoneLink> links) {
        batchJdbc.batchUpdate("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, "
                + "linked_seq, linked_by, linked_at) VALUES (?, ?, ?, ?, ?, ?, ?)", links, BATCH, (ps, l) -> {
                    ps.setString(1, l.projectId());
                    ps.setString(2, l.caseId());
                    ps.setString(3, l.milestoneId());
                    ps.setInt(4, l.disabled() ? 1 : 0);
                    ps.setLong(5, l.linkedSeq());
                    ps.setString(6, l.linkedBy());
                    ps.setObject(7, UtcTime.toDb(l.linkedAt()));
                });
        PlannerStatistics.refreshAfter(jdbc, PlannerStatistics.Table.TEST_CASE_MILESTONE, links.size());
    }

    /** Whether a milestone has a case linked to it, disabled there or not. */
    public boolean hasMilestoneLinks(String project, String milestoneId) {
        return !jdbc.sql(sqlBuilder.applyLimit("SELECT case_id FROM test_case_milestone WHERE project_id = :project "
                + "AND milestone_id = :milestone ORDER BY case_id", ":row_count"))
                .param("project", project).param("milestone", milestoneId).param("row_count", 1)
                .query(String.class).list().isEmpty();
    }

    /** As {@link #updateMilestoneLink} for many links, sent {@value #BATCH} per batch. */
    public void updateMilestoneLinks(List<@Valid MilestoneLink> links) {
        batchJdbc.batchUpdate("UPDATE test_case_milestone SET disabled_flag = ?, linked_seq = ?, linked_by = ?, "
                + "linked_at = ? WHERE project_id = ? AND case_id = ? AND milestone_id = ?", links, BATCH, (ps, link) -> {
                    ps.setInt(1, link.disabled() ? 1 : 0);
                    ps.setLong(2, link.linkedSeq());
                    ps.setString(3, link.linkedBy());
                    ps.setObject(4, UtcTime.toDb(link.linkedAt()));
                    ps.setString(5, link.projectId());
                    ps.setString(6, link.caseId());
                    ps.setString(7, link.milestoneId());
                });
    }

    /** Updates disabled flag and {@code linked_seq} on an existing case-milestone link. */
    public void updateMilestoneLink(String project, String caseId, String milestoneId, boolean disabled,
            @PositiveOrZero long linkedSeq, String linkedBy, Instant linkedAt) {
        jdbc.sql("UPDATE test_case_milestone SET disabled_flag = :disabled, linked_seq = :seq, "
                + "linked_by = :by, linked_at = :at WHERE project_id = :project AND case_id = :case "
                + "AND milestone_id = :milestone")
                .param("disabled", disabled ? 1 : 0).param("seq", linkedSeq).param("by", linkedBy)
                .param("at", UtcTime.toDb(linkedAt)).param("project", project).param("case", caseId)
                .param("milestone", milestoneId).update();
    }

    /** Unlinks cases from one milestone; returns how many of them were linked. */
    public int unlinkCases(String project, String milestoneId, Collection<String> caseIds) {
        int unlinked = 0;
        for (List<String> chunk : InLists.chunks(caseIds)) {
            unlinked += jdbc.sql("DELETE FROM test_case_milestone WHERE project_id = :project AND milestone_id = :milestone "
                    + "AND case_id IN (:ids)")
                    .param("project", project).param("milestone", milestoneId).param("ids", chunk).update();
        }
        return unlinked;
    }

    // ---- aliases

    /** Records rename aliases that do not already exist for {@code (project, old_case_id)}; returns newly inserted count. */
    public int insertAliases(String project, List<Alias> aliases, String recordedBy, Instant recordedAt) {
        String insert = sqlBuilder.generateInsertUnlessKey("test_case_alias", ALIAS_COLUMNS, ALIAS_KEY).sql();
        int[] inserted = namedBatch.batchUpdate(insert, aliases.stream()
                .map(a -> new MapSqlParameterSource("project_id", project).addValue("old_case_id", a.oldCaseId())
                        .addValue("new_case_id", a.newCaseId()).addValue("recorded_by", recordedBy)
                        .addValue("recorded_at", UtcTime.toDb(recordedAt))).toArray(MapSqlParameterSource[]::new));
        return (int) Arrays.stream(inserted).filter(rows -> rows == 1).count();
    }

    /** Latest rename target of each old case id, where one exists. */
    public Map<String, String> aliasesOf(String project, Collection<String> oldCaseIds) {
        Map<String, String> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(oldCaseIds)) {
            jdbc.sql("SELECT old_case_id, new_case_id FROM test_case_alias "
                    + "WHERE project_id = :project AND old_case_id IN (:ids)")
                    .param("project", project).param("ids", chunk)
                    .query((rs, _) -> new Alias(rs.getString(1), rs.getString(2))).list()
                    .forEach(a -> out.put(a.oldCaseId(), a.newCaseId()));
        }
        return out;
    }

    /**
     * Every rename involving {@code caseId} (as old or new id), ordered chronologically. The two sides are two lookups, by the
     * primary key and by the index of the new number, joined with UNION ALL: an OR of them could use neither index.
     */
    public List<CaseAlias> aliasesByCase(String project, String caseId) {
        return jdbc.sql("SELECT a.old_case_id, a.new_case_id, a.recorded_by, a.recorded_at FROM ("
                + "SELECT old_case_id, new_case_id, recorded_by, recorded_at FROM test_case_alias "
                + "WHERE project_id = :project AND old_case_id = :case "
                + "UNION ALL SELECT old_case_id, new_case_id, recorded_by, recorded_at FROM test_case_alias "
                + "WHERE project_id = :project AND new_case_id = :case AND old_case_id <> :case) a "
                + "ORDER BY a.recorded_at, a.old_case_id")
                .param("project", project).param("case", caseId)
                .query((rs, _) -> new CaseAlias(rs.getString(1), rs.getString(2), rs.getString(3),
                        Objects.requireNonNull(UtcTime.read(rs, "recorded_at"))))
                .list();
    }

    // ---- unmet candidates

    /**
     * Keyset page of the active, enabled cases of a milestone that {@code view} may show and whose id or title contains
     * {@code contains} (null: every one), ordered by its number after {@code afterCaseId}. A case that passed on a retry is a
     * candidate of the unmet and of the failed ones; its latest results decide whether it is unstable.
     */
    public List<CaseCandidate> milestoneCasePage(String project, String milestone, MilestoneCaseView view,
            @Nullable String contains, String afterCaseId, int limit, boolean includeCi) {
        String sql = candidatesSql(includeCi, view, CaseNumbers.AFTER) + (contains == null ? ""
                : "AND (LOWER(tcm.case_id) LIKE LOWER(:contains) ESCAPE '\\' OR LOWER(c.title) LIKE LOWER(:contains) ESCAPE '\\' "
                + "OR LOWER(c.summary) LIKE LOWER(:contains) ESCAPE '\\') ")
                + CaseNumbers.ORDER;
        var spec = candidates(sql, project, milestone, limit).params(CaseNumbers.startingAfter(afterCaseId));
        if (contains != null) {
            spec = spec.param("contains", LikePattern.contains(contains));
        }
        return spec.query((rs, _) -> candidateRow(rs)).list();
    }

    /**
     * As {@link #milestoneCasePage} for the cases of one kind after a number of that kind, in the order of the numbers. For a
     * caller that orders the kinds itself, whatever the collation of the database does with their codes.
     */
    public List<CaseCandidate> milestoneCasePageOfKind(String project, String milestone, MilestoneCaseView view,
            String kindCode, long afterNumber, int limit, boolean includeCi) {
        String sql = candidatesSql(includeCi, view, "c.kind_code = :kind AND c.kind_seq > :afterNumber ")
                + "ORDER BY c.kind_seq";
        return candidates(sql, project, milestone, limit).param("kind", kindCode).param("afterNumber", afterNumber)
                .query((rs, _) -> candidateRow(rs)).list();
    }

    private JdbcClient.StatementSpec candidates(String orderedSql, String project, String milestone, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit(orderedSql, ":row_count")).param("project", project).param("milestone", milestone)
                .param("activeState", TestCaseState.ACTIVE.token()).param("row_count", limit)
                .param("passOutcome", TestOutcome.PASS.name()).param("skipOutcome", TestOutcome.SKIP.name())
                .param("failedOutcomes", List.of(TestOutcome.FAIL.name(), TestOutcome.ERROR.name()));
    }

    private static CaseCandidate candidateRow(ResultSet rs) throws SQLException {
        String outcome = rs.getString(4);
        return new CaseCandidate(rs.getString(1), rs.getString(2), rs.getString(3),
                outcome == null ? null : TestOutcome.valueOf(outcome), rs.getInt(5) == 1);
    }

    /** The active, enabled cases of a milestone from {@code after} on that {@code view} may show, without their order. */
    private static String candidatesSql(boolean includeCi, MilestoneCaseView view, String after) {
        String seqCol = includeCi ? "s.publish_seq" : "s.non_ci_publish_seq";
        String outCol = includeCi ? "s.outcome" : "s.non_ci_outcome";
        String flakyCol = includeCi ? "s.flaky_flag" : "s.non_ci_flaky_flag";
        String shown = switch (view) {
            case ALL -> "";
            case UNMET -> "AND (" + outCol + " IS NULL OR " + outCol + " <> :passOutcome OR " + flakyCol + " = 1) ";
            case FAILED -> "AND (" + outCol + " IN (:failedOutcomes) OR (" + outCol + " = :passOutcome AND " + flakyCol + " = 1)) ";
            case NOT_RUN -> "AND (" + outCol + " IS NULL OR " + outCol + " = :skipOutcome) ";
        };
        return "SELECT tcm.case_id, c.kind_code, c.title, " + outCol + ", " + flakyCol + " "
                + "FROM test_case_milestone tcm "
                + "JOIN test_case c ON c.project_id = tcm.project_id AND c.id = tcm.case_id "
                + "LEFT JOIN test_case_state s ON s.project_id = tcm.project_id AND s.milestone_id = tcm.milestone_id "
                + "AND s.case_id = tcm.case_id AND " + seqCol + " > tcm.linked_seq "
                + "WHERE tcm.project_id = :project AND tcm.milestone_id = :milestone AND tcm.disabled_flag = 0 "
                + "AND c.state = :activeState AND " + after + shown;
    }

    static Case caseRow(ResultSet rs) throws SQLException {
        String rawPriority = rs.getString("priority");
        TestCasePriority priority = rawPriority == null ? null : TestCasePriority.valueOf(rawPriority);
        return new Case(rs.getString("id"), rs.getString("project_id"), rs.getString("kind_code"),
                rs.getLong("kind_seq"), rs.getLong("case_no"), rs.getString("title"), rs.getString("summary"), rs.getString("purpose"),
                rs.getString("preconditions"), rs.getString("inputs"), rs.getString("steps"),
                rs.getString("expected_result"), rs.getString("postconditions"), rs.getString("environment"), priority,
                rs.getString("test_ref"), rs.getString("test_ref_hash"), rs.getString("test_ref_key"),
                rs.getString("framework"), rs.getString("source_path"), rs.getString("prior_id"),
                TestCaseState.valueOf(rs.getString("state")), rs.getLong("version"),
                rs.getString("created_by"), Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                rs.getString("updated_by"), Objects.requireNonNull(UtcTime.read(rs, "updated_at")));
    }

    private static MilestoneLink linkRow(ResultSet rs) throws SQLException {
        return new MilestoneLink(rs.getString("project_id"), rs.getString("case_id"), rs.getString("milestone_id"),
                rs.getInt("disabled_flag") == 1, rs.getLong("linked_seq"), rs.getString("linked_by"),
                Objects.requireNonNull(UtcTime.read(rs, "linked_at")));
    }

    /** The ids of a collection of cases, in iteration order. */
    public static List<String> ids(Collection<Case> cases) {
        List<String> out = new ArrayList<>(cases.size());
        cases.forEach(c -> out.add(c.id()));
        return out;
    }
}
