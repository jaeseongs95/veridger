// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestTagState;

/**
 * The tags of the test cases of a project ({@code test_tag}) and the cases that carry them ({@code test_case_tag}). A tag is never
 * deleted: a retired one stays on its cases. Like every repository it joins the transaction of its caller and opens none; the
 * callers that write hold the row of the project.
 */
@Repository
@RequiredArgsConstructor
public class TestTagRepository {

    /** A tag of a project: its code never changes, its name and its state do. */
    public record Tag(String projectId, String code, String name, TestTagState state, long version, String createdBy,
            Instant createdAt) {
    }

    /** A tag that a case carries. */
    public record CaseTag(String projectId, String caseId, String code) {
    }

    private static final String TAG_COLUMNS = "project_id, tag_code, name, state, version, created_by, created_at";

    private static final int BATCH = 1000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final SqlBuilder sqlBuilder;

    // ---- tags

    /** The tag of the project with this code. */
    public Optional<Tag> find(String project, String code) {
        return jdbc.sql("SELECT " + TAG_COLUMNS + " FROM test_tag WHERE project_id = :project AND tag_code = :code")
                .param("project", project).param("code", code).query((rs, _) -> tagRow(rs)).optional();
    }

    /** The tag of the project with this name; a name belongs to one tag of a project. */
    public Optional<Tag> findByName(String project, String name) {
        return jdbc.sql("SELECT " + TAG_COLUMNS + " FROM test_tag WHERE project_id = :project AND name = :name")
                .param("project", project).param("name", name).query((rs, _) -> tagRow(rs)).optional();
    }

    /** The tags of the project with these codes, by code; a code without a tag is left out. */
    public Map<String, Tag> tags(String project, Collection<String> codes) {
        Map<String, Tag> out = new HashMap<>();
        InLists.read(codes, chunk -> jdbc.sql("SELECT " + TAG_COLUMNS + " FROM test_tag WHERE project_id = :project "
                + "AND tag_code IN (:codes)").param("project", project).param("codes", chunk)
                .query((rs, _) -> tagRow(rs)).list()).forEach(tag -> out.put(tag.code(), tag));
        return out;
    }

    /** The tags of a project in the order of their code after {@code afterCode}, at most {@code limit}. */
    public List<Tag> page(String project, String afterCode, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + TAG_COLUMNS + " FROM test_tag WHERE project_id = :project "
                + "AND tag_code > :after ORDER BY tag_code", ":row_count"))
                .param("project", project).param("after", afterCode).param("row_count", limit)
                .query((rs, _) -> tagRow(rs)).list();
    }

    /** Every tag of a project, the retired ones too, in the order of their code. */
    public List<Tag> all(String project) {
        return jdbc.sql("SELECT " + TAG_COLUMNS + " FROM test_tag WHERE project_id = :project ORDER BY tag_code")
                .param("project", project).query((rs, _) -> tagRow(rs)).list();
    }

    /** The active tags of a project in the order of their code. */
    public List<Tag> active(String project) {
        return jdbc.sql("SELECT " + TAG_COLUMNS + " FROM test_tag WHERE project_id = :project AND state = :state "
                + "ORDER BY tag_code").param("project", project).param("state", TestTagState.ACTIVE.token())
                .query((rs, _) -> tagRow(rs)).list();
    }

    public void insert(Tag tag) {
        jdbc.sql("INSERT INTO test_tag (" + TAG_COLUMNS + ") VALUES (:project, :code, :name, :state, :version, :by, :at)")
                .param("project", tag.projectId()).param("code", tag.code()).param("name", tag.name())
                .param("state", tag.state().token()).param("version", tag.version()).param("by", tag.createdBy())
                .param("at", UtcTime.toDb(tag.createdAt())).update();
    }

    /** Writes the name and the state of a tag; false when the project has no such tag at that version. */
    public boolean update(Tag tag, long expectedVersion) {
        return jdbc.sql("UPDATE test_tag SET name = :name, state = :state, version = version + 1 "
                + "WHERE project_id = :project AND tag_code = :code AND version = :expected")
                .param("name", tag.name()).param("state", tag.state().token()).param("project", tag.projectId())
                .param("code", tag.code()).param("expected", expectedVersion).update() == 1;
    }

    // ---- the tags of the cases

    /** The tags of each of the cases, in the order of their name; a case without a tag is left out. */
    public Map<String, List<Tag>> tagsOfCases(String project, Collection<String> caseIds) {
        Map<String, List<Tag>> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            jdbc.sql("SELECT t.case_id, g.project_id, g.tag_code, g.name, g.state, g.version, g.created_by, g.created_at "
                    + "FROM test_case_tag t JOIN test_tag g ON g.project_id = t.project_id AND g.tag_code = t.tag_code "
                    + "WHERE t.project_id = :project AND t.case_id IN (:ids) ORDER BY t.case_id, g.name")
                    .param("project", project).param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), tagRow(rs))).list()
                    .forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new ArrayList<>()).add(e.getValue()));
        }
        return out;
    }

    /** Which of the tags each case of the project carries, by case; a case that carries none of them is left out. */
    public Map<String, Set<String>> casesOfTags(String project, Collection<String> codes) {
        Map<String, Set<String>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(codes)) {
            jdbc.sql("SELECT case_id, tag_code FROM test_case_tag WHERE project_id = :project AND tag_code IN (:codes)")
                    .param("project", project).param("codes", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2))).list()
                    .forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new TreeSet<>()).add(e.getValue()));
        }
        return out;
    }

    public void attach(List<CaseTag> links) {
        batchJdbc.batchUpdate("INSERT INTO test_case_tag (project_id, case_id, tag_code) VALUES (?, ?, ?)", links, BATCH,
                (ps, link) -> {
                    ps.setString(1, link.projectId());
                    ps.setString(2, link.caseId());
                    ps.setString(3, link.code());
                });
    }

    public void detach(List<CaseTag> links) {
        batchJdbc.batchUpdate("DELETE FROM test_case_tag WHERE project_id = ? AND case_id = ? AND tag_code = ?", links, BATCH,
                (ps, link) -> {
                    ps.setString(1, link.projectId());
                    ps.setString(2, link.caseId());
                    ps.setString(3, link.code());
                });
    }

    private static Tag tagRow(ResultSet rs) throws SQLException {
        return new Tag(rs.getString("project_id"), rs.getString("tag_code"), rs.getString("name"),
                TestTagState.valueOf(rs.getString("state")), rs.getLong("version"), rs.getString("created_by"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")));
    }
}
