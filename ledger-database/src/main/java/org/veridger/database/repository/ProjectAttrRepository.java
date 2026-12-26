// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.ProjectId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;

/**
 * The attributes of projects: their definitions ({@code project_attr_def}) and the values of each project ({@code project_attr}).
 * A definition is inserted and updated, never deleted (it is retired by its state). The values of one attribute of a project are
 * replaced as a whole: the old rows are deleted and the new ones inserted in the transaction of the change, which also raises the
 * version of the project.
 */
@Repository
@Validated
@RequiredArgsConstructor
public class ProjectAttrRepository {

    private static final String DEF_COLUMNS = "attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, "
            + "required_flag, system_flag, max_count, default_val, show_when, sort_order, state, version, created_by, created_at";
    private static final String VALUE_COLUMNS = "project_id, attr_name, val_key, val_group, val_code, val_text, main_flag";

    private final JdbcClient jdbc;

    /** Every definition, in the order of display (sort order, then name). */
    public List<ProjectAttrDef> definitions() {
        return jdbc.sql("SELECT " + DEF_COLUMNS + " FROM project_attr_def ORDER BY sort_order, attr_name")
                .query((rs, _) -> readDef(rs)).list();
    }

    public Optional<ProjectAttrDef> findDefinition(String name) {
        return jdbc.sql("SELECT " + DEF_COLUMNS + " FROM project_attr_def WHERE attr_name = :name")
                .param("name", name).query((rs, _) -> readDef(rs)).optional();
    }

    public void insertDefinition(@Valid ProjectAttrDef def) {
        defParams(jdbc.sql("INSERT INTO project_attr_def (" + DEF_COLUMNS + ") VALUES (:name, :nameKo, :nameEn, :type, "
                + ":codeGroup, :multi, :main, :required, :system, :maxCount, :defaultValue, :showWhen, :sortOrder, :state, "
                + "0, :createdBy, :createdAt)"), def)
                .param("createdBy", def.createdBy().value())
                .param("createdAt", UtcTime.toDb(def.createdAt()))
                .update();
    }

    /**
     * Changes a definition and raises its version, but only while the row still has {@code expectedVersion}. False when another
     * change got there first (or the definition does not exist): nothing was written. The name, creator and creation time stay.
     */
    public boolean updateDefinition(@Valid ProjectAttrDef def, long expectedVersion) {
        return defParams(jdbc.sql("UPDATE project_attr_def SET name_ko = :nameKo, name_en = :nameEn, val_type = :type, "
                + "code_group = :codeGroup, multi_use = :multi, main_use = :main, required_flag = :required, "
                + "system_flag = :system, max_count = :maxCount, default_val = :defaultValue, show_when = :showWhen, "
                + "sort_order = :sortOrder, state = :state, version = version + 1 WHERE attr_name = :name "
                + "AND version = :expected"), def)
                .param("expected", expectedVersion)
                .update() == 1;
    }

    /**
     * Locks the definition until the transaction ends without changing it: a change of its default waits, and a default that is
     * read behind the lock stays in effect until then.
     */
    public void holdDefinition(String name) {
        jdbc.sql("UPDATE project_attr_def SET version = version WHERE attr_name = :name").param("name", name).update();
    }

    /** The projects that store no value of the attribute, so its default is in effect for them. */
    public List<ProjectId> projectsFollowingDefault(String name) {
        return jdbc.sql("SELECT p.id FROM project p WHERE NOT EXISTS (SELECT 1 FROM project_attr a "
                + "WHERE a.project_id = p.id AND a.attr_name = :name) ORDER BY p.id")
                .param("name", name).query((rs, _) -> ProjectId.of(rs.getString("id"))).list();
    }

    /** Whether any project holds a value of the attribute. */
    public boolean inUse(String name) {
        return jdbc.sql("SELECT COUNT(*) FROM project_attr WHERE attr_name = :name").param("name", name)
                .query(Long.class).single() > 0;
    }

    /** Number of distinct projects currently referencing {@code (group, code)} in any project attribute. */
    public long countProjectsUsingCode(CodeGroup group, CodeValue code) {
        return jdbc.sql("SELECT COUNT(DISTINCT project_id) FROM project_attr "
                + "WHERE val_group = :group AND val_code = :code")
                .param("group", group.name())
                .param("code", code.value())
                .query(Long.class)
                .single();
    }

    /** Number of distinct projects referencing each code in {@code group}, keyed by code value. */
    public Map<String, Long> countProjectsByCodeInGroup(CodeGroup group) {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.sql("SELECT val_code, COUNT(DISTINCT project_id) AS n FROM project_attr "
                + "WHERE val_group = :group AND val_code IS NOT NULL GROUP BY val_code ORDER BY val_code")
                .param("group", group.name())
                .query(rs -> {
                    out.put(rs.getString("val_code"), rs.getLong("n"));
                });
        return out;
    }

    /**
     * The number of projects by the main code of a code attribute, and under {@code null} the number of projects that have no
     * main code of it. Every project counts once.
     */
    public Map<@Nullable String, Long> countByMainCode(String attr) {
        return countByMainCode(attr, null);
    }

    /**
     * Same as {@link #countByMainCode(String)}, narrowed to {@code allowedProjects} when non-null (empty yields zero).
     */
    public Map<@Nullable String, Long> countByMainCode(String attr, @Nullable Collection<ProjectId> allowedProjects) {
        if (allowedProjects == null) {
            Map<@Nullable String, Long> counts = new LinkedHashMap<>();
            jdbc.sql("""
                    SELECT a.val_code AS code, COUNT(*) AS n FROM project p
                      JOIN project_attr a ON a.project_id = p.id AND a.attr_name = :attr AND a.main_flag = 1
                     GROUP BY a.val_code ORDER BY a.val_code""")
                    .param("attr", attr).query(rs -> {
                        counts.put(rs.getString("code"), rs.getLong("n"));
                    });
            long without = jdbc.sql("""
                    SELECT COUNT(*) FROM project p WHERE NOT EXISTS (SELECT 1 FROM project_attr a
                     WHERE a.project_id = p.id AND a.attr_name = :attr AND a.main_flag = 1)""")
                    .param("attr", attr).query(Long.class).single();
            counts.put(null, without);
            return counts;
        }
        Map<@Nullable String, Long> counts = new LinkedHashMap<>();
        if (allowedProjects.isEmpty()) {
            counts.put(null, 0L);
            return counts;
        }
        Map<String, Long> byCode = new TreeMap<>();
        long without = 0L;
        List<String> ids = allowedProjects.stream().map(ProjectId::value).sorted().toList();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("""
                    SELECT a.val_code AS code, COUNT(*) AS n FROM project p
                      JOIN project_attr a ON a.project_id = p.id AND a.attr_name = :attr AND a.main_flag = 1
                     WHERE p.id IN (:projects)
                     GROUP BY a.val_code ORDER BY a.val_code""")
                    .param("attr", attr).param("projects", chunk).query(rs -> {
                        byCode.merge(rs.getString("code"), rs.getLong("n"), Long::sum);
                    });
            without += jdbc.sql("""
                    SELECT COUNT(*) FROM project p WHERE p.id IN (:projects) AND NOT EXISTS (SELECT 1 FROM project_attr a
                     WHERE a.project_id = p.id AND a.attr_name = :attr AND a.main_flag = 1)""")
                    .param("attr", attr).param("projects", chunk).query(Long.class).single();
        }
        counts.putAll(byCode);
        counts.put(null, without);
        return counts;
    }

    /** The stored values of one project, by attribute, a main code first. */
    public List<ProjectAttrValue> values(String projectId) {
        return jdbc.sql("SELECT " + VALUE_COLUMNS + " FROM project_attr WHERE project_id = :project "
                + "ORDER BY attr_name, main_flag DESC, val_key").param("project", projectId)
                .query((rs, _) -> readValue(rs)).list();
    }

    /** The stored values of every project, by project id (projects without values are absent). */
    public Map<String, List<ProjectAttrValue>> allValues() {
        Map<String, List<ProjectAttrValue>> byProject = new LinkedHashMap<>();
        jdbc.sql("SELECT " + VALUE_COLUMNS + " FROM project_attr ORDER BY project_id, attr_name, main_flag DESC, val_key")
                .query(rs -> {
                    byProject.computeIfAbsent(rs.getString("project_id"), _ -> new ArrayList<>()).add(readValue(rs));
                });
        return byProject;
    }

    /** Replaces the values of one attribute of a project with {@code values} (none removes them). */
    public void replace(String projectId, String attr, Collection<@Valid ProjectAttrValue> values, ActorId actor,
            Instant at) {
        jdbc.sql("DELETE FROM project_attr WHERE project_id = :project AND attr_name = :attr")
                .param("project", projectId).param("attr", attr).update();
        for (ProjectAttrValue value : values) {
            CodeGroup group = value.group();
            CodeValue code = value.code();
            jdbc.sql("INSERT INTO project_attr (" + VALUE_COLUMNS + ", created_by, created_at) VALUES (:project, :attr, "
                    + ":key, :group, :code, :text, :main, :createdBy, :createdAt)")
                    .param("project", projectId)
                    .param("attr", attr)
                    .param("key", value.key())
                    .param("group", group == null ? null : group.name())
                    .param("code", code == null ? null : code.value())
                    .param("text", value.text())
                    .param("main", value.mainFlag())
                    .param("createdBy", actor.value())
                    .param("createdAt", UtcTime.toDb(at))
                    .update();
        }
    }

    private static JdbcClient.StatementSpec defParams(JdbcClient.StatementSpec spec, ProjectAttrDef def) {
        CodeGroup codeGroup = def.codeGroup();
        return spec.param("name", def.name())
                .param("nameKo", def.nameKo())
                .param("nameEn", def.nameEn())
                .param("type", def.type().name())
                .param("codeGroup", codeGroup == null ? null : codeGroup.name())
                .param("multi", def.multiUse())
                .param("main", def.mainUse())
                .param("required", def.requiredFlag())
                .param("system", def.systemFlag())
                .param("maxCount", def.maxCount())
                .param("defaultValue", def.defaultValue())
                .param("showWhen", def.showWhen())
                .param("sortOrder", def.sortOrder())
                .param("state", def.state().name());
    }

    private static ProjectAttrDef readDef(ResultSet rs) throws SQLException {
        String group = rs.getString("code_group");
        return new ProjectAttrDef(rs.getString("attr_name"), rs.getString("name_ko"), rs.getString("name_en"),
                AttributeFormat.valueOf(rs.getString("val_type")), group == null ? null : CodeGroup.valueOf(group),
                rs.getInt("multi_use"), rs.getInt("main_use"), rs.getInt("required_flag"),
                rs.getInt("system_flag"), rs.getInt("max_count"), rs.getString("default_val"),
                rs.getString("show_when"), rs.getInt("sort_order"), CodeState.valueOf(rs.getString("state")),
                rs.getLong("version"), ActorId.ofStored(rs.getString("created_by")),
                UtcTime.read(rs, "created_at"));
    }

    private static ProjectAttrValue readValue(ResultSet rs) throws SQLException {
        String group = rs.getString("val_group");
        String code = rs.getString("val_code");
        return new ProjectAttrValue(rs.getString("attr_name"), rs.getString("val_key"),
                group == null ? null : CodeGroup.valueOf(group), code == null ? null : CodeValue.of(code),
                rs.getString("val_text"), rs.getInt("main_flag"));
    }
}
