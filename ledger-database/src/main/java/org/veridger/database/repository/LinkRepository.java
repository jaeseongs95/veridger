// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueRuleLink;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.workrule.WorkRuleId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;

/**
 * The five link tables ({@code issue_task}, {@code issue_spec}, {@code spec_task}, {@code issue_relation},
 * {@code criterion_link}). Links are the only rows deleted (UNLINK; history retains {@code before_data}).
 */
@Repository
@Validated
public class LinkRepository {

    private final JdbcClient jdbc;

    public LinkRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean add(IssueTaskLink link) {
        return jdbc.sql("INSERT INTO issue_task (issue_id, task_id, created_by) "
                + "SELECT i.id, :task, :by FROM issue i WHERE i.id = :issue "
                + "AND NOT EXISTS (SELECT 1 FROM issue_task x WHERE x.issue_id = :issue AND x.task_id = :task)")
                .param("task", link.taskId().value())
                .param("by", Objects.requireNonNull(link.createdBy()).value())
                .param("issue", link.issueId().value())
                .update() == 1;
    }

    public boolean remove(IssueId issue, TaskId task) {
        return jdbc.sql("DELETE FROM issue_task WHERE issue_id = :issue AND task_id = :task")
                .param("issue", issue.value()).param("task", task.value()).update() == 1;
    }

    public List<IssueTaskLink> tasksOf(IssueId issue) {
        return jdbc.sql("SELECT issue_id, task_id, created_by FROM issue_task WHERE issue_id = :issue "
                + "ORDER BY task_id").param("issue", issue.value())
                .query((rs, _) -> new IssueTaskLink(IssueId.of(rs.getString("issue_id")),
                        TaskId.of(rs.getString("task_id")), ActorId.ofStored(rs.getString("created_by"))))
                .list();
    }

    public boolean add(IssueSpecLink link) {
        return jdbc.sql("INSERT INTO issue_spec (issue_id, spec_id, created_by) "
                + "SELECT i.id, :spec, :by FROM issue i WHERE i.id = :issue "
                + "AND NOT EXISTS (SELECT 1 FROM issue_spec x WHERE x.issue_id = :issue AND x.spec_id = :spec)")
                .param("spec", link.specId().value())
                .param("by", Objects.requireNonNull(link.createdBy()).value())
                .param("issue", link.issueId().value())
                .update() == 1;
    }

    public boolean remove(IssueId issue, SpecId spec) {
        return jdbc.sql("DELETE FROM issue_spec WHERE issue_id = :issue AND spec_id = :spec")
                .param("issue", issue.value()).param("spec", spec.value()).update() == 1;
    }

    public boolean add(SpecTaskLink link) {
        return jdbc.sql("INSERT INTO spec_task (spec_id, task_id, created_by) "
                + "SELECT s.id, :task, :by FROM spec s WHERE s.id = :spec "
                + "AND NOT EXISTS (SELECT 1 FROM spec_task x WHERE x.spec_id = :spec AND x.task_id = :task)")
                .param("task", link.taskId().value())
                .param("by", Objects.requireNonNull(link.createdBy()).value())
                .param("spec", link.specId().value())
                .update() == 1;
    }

    public boolean remove(SpecId spec, TaskId task) {
        return jdbc.sql("DELETE FROM spec_task WHERE spec_id = :spec AND task_id = :task")
                .param("spec", spec.value()).param("task", task.value()).update() == 1;
    }

    public boolean add(@Valid IssueRelation relation) {
        return jdbc.sql("INSERT INTO issue_relation (a, b, kind, created_by) "
                + "SELECT i.id, :b, :kind, :by FROM issue i WHERE i.id = :a "
                + "AND NOT EXISTS (SELECT 1 FROM issue_relation x WHERE x.a = :a AND x.b = :b AND x.kind = :kind)")
                .param("b", relation.b().value())
                .param("kind", relation.relation().value())
                .param("by", Objects.requireNonNull(relation.createdBy()).value())
                .param("a", relation.a().value())
                .update() == 1;
    }

    public boolean remove(@Valid IssueRelation relation) {
        return jdbc.sql("DELETE FROM issue_relation WHERE a = :a AND b = :b AND kind = :kind")
                .param("a", relation.a().value()).param("b", relation.b().value())
                .param("kind", relation.relation().value()).update() == 1;
    }

    /** How many stored relations have this kind: the direction of a kind cannot change while there are some. */
    public long countRelations(CodeValue kind) {
        return jdbc.sql("SELECT COUNT(*) FROM issue_relation WHERE kind = :kind").param("kind", kind.value())
                .query(Long.class).single();
    }

    public List<IssueRelation> relationsOf(IssueId issue) {
        // the two ends of a relation are never the same issue (IssueRelation), so the two branches are strictly disjoint and each can use its own index
        return jdbc.sql("SELECT a, b, kind, created_by FROM ("
                + "SELECT a, b, kind, created_by FROM issue_relation WHERE a = :i "
                + "UNION ALL "
                + "SELECT a, b, kind, created_by FROM issue_relation WHERE b = :i"
                + ") r ORDER BY a, b, kind").param("i", issue.value())
                .query((rs, _) -> new IssueRelation(IssueId.of(rs.getString("a")), IssueId.of(rs.getString("b")),
                        CodeValue.of(rs.getString("kind")), ActorId.ofStored(rs.getString("created_by"))))
                .list();
    }

    private static final String INSERT_TASK_LINK = "INSERT INTO criterion_link (link_key, criterion_id, task_id, created_by) "
            + "SELECT :key, c.id, :target, :by FROM milestone_criterion c WHERE c.id = :criterion "
            + "AND NOT EXISTS (SELECT 1 FROM criterion_link x WHERE x.link_key = :key)";
    private static final String INSERT_ISSUE_LINK = "INSERT INTO criterion_link (link_key, criterion_id, issue_id, created_by) "
            + "SELECT :key, c.id, :target, :by FROM milestone_criterion c WHERE c.id = :criterion "
            + "AND NOT EXISTS (SELECT 1 FROM criterion_link x WHERE x.link_key = :key)";
    private static final String INSERT_SPEC_LINK = "INSERT INTO criterion_link (link_key, criterion_id, spec_id, created_by) "
            + "SELECT :key, c.id, :target, :by FROM milestone_criterion c WHERE c.id = :criterion "
            + "AND NOT EXISTS (SELECT 1 FROM criterion_link x WHERE x.link_key = :key)";

    public boolean add(@Valid CriterionLink link) {
        String sql;
        String target;
        if (link.taskId() != null) {
            sql = INSERT_TASK_LINK;
            target = link.taskId().value();
        } else if (link.issueId() != null) {
            sql = INSERT_ISSUE_LINK;
            target = link.issueId().value();
        } else {
            sql = INSERT_SPEC_LINK;
            target = Objects.requireNonNull(link.specId()).value();
        }
        return jdbc.sql(sql)
                .param("key", link.linkKey())
                .param("target", target)
                .param("by", Objects.requireNonNull(link.createdBy()).value())
                .param("criterion", link.criterionId().value())
                .update() == 1;
    }

    public boolean remove(@Valid CriterionLink link) {
        return jdbc.sql("DELETE FROM criterion_link WHERE link_key = :key").param("key", link.linkKey())
                .update() == 1;
    }

    public boolean add(IssueRuleLink link) {
        return jdbc.sql("INSERT INTO issue_rule_link (issue_id, rule_id, created_by) "
                + "SELECT i.id, :rule, :by FROM issue i WHERE i.id = :issue "
                + "AND NOT EXISTS (SELECT 1 FROM issue_rule_link x WHERE x.issue_id = :issue AND x.rule_id = :rule)")
                .param("rule", link.ruleId().value())
                .param("by", Objects.requireNonNull(link.createdBy()).value())
                .param("issue", link.issueId().value())
                .update() == 1;
    }

    public boolean remove(IssueId issue, WorkRuleId rule) {
        return jdbc.sql("DELETE FROM issue_rule_link WHERE issue_id = :issue AND rule_id = :rule")
                .param("issue", issue.value()).param("rule", rule.value()).update() == 1;
    }

    public List<IssueRuleLink> rulesOfIssue(IssueId issue) {
        return jdbc.sql("SELECT issue_id, rule_id, created_by FROM issue_rule_link WHERE issue_id = :issue "
                + "ORDER BY rule_id")
                .param("issue", issue.value())
                .query((rs, _) -> new IssueRuleLink(IssueId.of(rs.getString("issue_id")),
                        WorkRuleId.of(rs.getString("rule_id")), ActorId.ofStored(rs.getString("created_by"))))
                .list();
    }

    public List<String> issuesOfRule(WorkRuleId rule) {
        return jdbc.sql("SELECT issue_id FROM issue_rule_link WHERE rule_id = :rule ORDER BY issue_id")
                .param("rule", rule.value()).query((rs, _) -> rs.getString(1)).list();
    }

    public Map<String, List<String>> issuesOfRulesInProject(String projectId) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        jdbc.sql("SELECT l.rule_id, l.issue_id FROM issue_rule_link l JOIN issue i ON i.id = l.issue_id "
                + "WHERE i.project_id = :project ORDER BY l.rule_id, l.issue_id")
                .param("project", projectId)
                .query((rs, _) -> Map.entry(rs.getString("rule_id"), rs.getString("issue_id")))
                .list()
                .forEach(entry -> out.computeIfAbsent(entry.getKey(), _ -> new ArrayList<>()).add(entry.getValue()));
        return out;
    }

    /** Ids of the criteria linked to an issue, in id order. */
    public List<String> criteriaOfIssue(IssueId issue) {
        return jdbc.sql("SELECT criterion_id FROM criterion_link WHERE issue_id = :i ORDER BY criterion_id")
                .param("i", issue.value()).query((rs, _) -> rs.getString(1)).list();
    }

    /** Ids of the criteria linked to a spec, in id order. */
    public List<String> criteriaOfSpec(SpecId spec) {
        return jdbc.sql("SELECT criterion_id FROM criterion_link WHERE spec_id = :s ORDER BY criterion_id")
                .param("s", spec.value()).query((rs, _) -> rs.getString(1)).list();
    }

    /** Ids of the criteria linked to a task, in id order. */
    public List<String> criteriaOfTask(TaskId task) {
        return jdbc.sql("SELECT criterion_id FROM criterion_link WHERE task_id = :t ORDER BY criterion_id")
                .param("t", task.value()).query((rs, _) -> rs.getString(1)).list();
    }

    /** Ids of the issues a task works on, in id order. */
    public List<String> issuesOfTask(TaskId task) {
        return jdbc.sql("SELECT issue_id FROM issue_task WHERE task_id = :t ORDER BY issue_id")
                .param("t", task.value()).query((rs, _) -> rs.getString(1)).list();
    }

    /** Ids of the specs linked to an issue, in id order. */
    public List<String> specsOfIssue(IssueId issue) {
        return jdbc.sql("SELECT spec_id FROM issue_spec WHERE issue_id = :i ORDER BY spec_id")
                .param("i", issue.value()).query((rs, _) -> rs.getString(1)).list();
    }

    /** Ids of the issues linked to a spec, in id order. */
    public List<String> issuesOfSpec(SpecId spec) {
        return jdbc.sql("SELECT issue_id FROM issue_spec WHERE spec_id = :s ORDER BY issue_id")
                .param("s", spec.value()).query((rs, _) -> rs.getString(1)).list();
    }

    /** Ids of the specs linked to a task, in id order. */
    public List<String> specsOfTask(TaskId task) {
        return jdbc.sql("SELECT spec_id FROM spec_task WHERE task_id = :t ORDER BY spec_id")
                .param("t", task.value()).query((rs, _) -> rs.getString(1)).list();
    }

    /** Ids of the tasks linked to a spec, in id order. */
    public List<String> tasksOfSpec(SpecId spec) {
        return jdbc.sql("SELECT task_id FROM spec_task WHERE spec_id = :s ORDER BY task_id")
                .param("s", spec.value()).query((rs, _) -> rs.getString(1)).list();
    }

    public List<CriterionLink> linksOf(CriterionId criterion) {
        return jdbc.sql("SELECT criterion_id, task_id, issue_id, spec_id, created_by FROM criterion_link "
                + "WHERE criterion_id = :c ORDER BY link_key").param("c", criterion.value())
                .query((rs, _) -> criterionLink(rs)).list();
    }

    private static CriterionLink criterionLink(ResultSet rs) throws SQLException {
        CriterionId crit = CriterionId.of(rs.getString("criterion_id"));
        ActorId by = ActorId.ofStored(rs.getString("created_by"));
        String task = rs.getString("task_id");
        if (task != null) {
            return CriterionLink.toTask(crit, TaskId.of(task), by);
        }
        String issue = rs.getString("issue_id");
        if (issue != null) {
            return CriterionLink.toIssue(crit, IssueId.of(issue), by);
        }
        return CriterionLink.toSpec(crit, SpecId.of(rs.getString("spec_id")), by);
    }

    // The reads of several items of one kind at once: one query per chunk of the ids, whatever their number. A result
    // is keyed by the id as the row holds it, so an id is answered by the rows of exactly that id. Each list has
    // the order of the query for one item (the key first, then the order of that query).

    private static final String TASKS_OF_ISSUES = "SELECT issue_id, task_id FROM issue_task WHERE issue_id IN (:ids) "
            + "ORDER BY issue_id, task_id";
    private static final String SPECS_OF_ISSUES = "SELECT issue_id, spec_id FROM issue_spec WHERE issue_id IN (:ids) "
            + "ORDER BY issue_id, spec_id";
    private static final String CRITERIA_OF_ISSUES = "SELECT issue_id, criterion_id FROM criterion_link "
            + "WHERE issue_id IN (:ids) ORDER BY issue_id, criterion_id";
    private static final String TASKS_OF_SPECS = "SELECT spec_id, task_id FROM spec_task WHERE spec_id IN (:ids) "
            + "ORDER BY spec_id, task_id";
    private static final String ISSUES_OF_SPECS = "SELECT spec_id, issue_id FROM issue_spec WHERE spec_id IN (:ids) "
            + "ORDER BY spec_id, issue_id";
    private static final String CRITERIA_OF_SPECS = "SELECT spec_id, criterion_id FROM criterion_link "
            + "WHERE spec_id IN (:ids) ORDER BY spec_id, criterion_id";
    private static final String ISSUES_OF_TASKS = "SELECT task_id, issue_id FROM issue_task WHERE task_id IN (:ids) "
            + "ORDER BY task_id, issue_id";
    private static final String SPECS_OF_TASKS = "SELECT task_id, spec_id FROM spec_task WHERE task_id IN (:ids) "
            + "ORDER BY task_id, spec_id";
    private static final String CRITERIA_OF_TASKS = "SELECT task_id, criterion_id FROM criterion_link "
            + "WHERE task_id IN (:ids) ORDER BY task_id, criterion_id";
    // a relation whose two ends are both asked is read by its first end only; the caller hands it to both ends
    private static final String RELATIONS_OF_ISSUES = "SELECT a, b, kind, created_by FROM ("
            + "SELECT a, b, kind, created_by FROM issue_relation WHERE a IN (:ids) "
            + "UNION ALL "
            + "SELECT a, b, kind, created_by FROM issue_relation WHERE b IN (:ids) AND a NOT IN (:ids)"
            + ") r ORDER BY a, b, kind";

    private Map<String, List<String>> idsRelatedTo(String sql, Collection<String> ids) {
        Map<String, List<String>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql(sql).param("ids", chunk).query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2))).list()
                    .forEach(row -> out.computeIfAbsent(row.getKey(), _ -> new ArrayList<>()).add(row.getValue()));
        }
        return out;
    }

    /** Ids of the tasks that each issue works with, in id order. */
    public Map<String, List<String>> tasksOfIssues(Collection<String> issues) {
        return idsRelatedTo(TASKS_OF_ISSUES, issues);
    }

    /** Ids of the specs linked to each issue, in id order. */
    public Map<String, List<String>> specsOfIssues(Collection<String> issues) {
        return idsRelatedTo(SPECS_OF_ISSUES, issues);
    }

    /** Ids of the criteria linked to each issue, in id order. */
    public Map<String, List<String>> criteriaOfIssues(Collection<String> issues) {
        return idsRelatedTo(CRITERIA_OF_ISSUES, issues);
    }

    /** Ids of the tasks linked to each spec, in id order. */
    public Map<String, List<String>> tasksOfSpecs(Collection<String> specs) {
        return idsRelatedTo(TASKS_OF_SPECS, specs);
    }

    /** Ids of the issues linked to each spec, in id order. */
    public Map<String, List<String>> issuesOfSpecs(Collection<String> specs) {
        return idsRelatedTo(ISSUES_OF_SPECS, specs);
    }

    /** Ids of the criteria linked to each spec, in id order. */
    public Map<String, List<String>> criteriaOfSpecs(Collection<String> specs) {
        return idsRelatedTo(CRITERIA_OF_SPECS, specs);
    }

    /** Ids of the issues that each task works on, in id order. */
    public Map<String, List<String>> issuesOfTasks(Collection<String> tasks) {
        return idsRelatedTo(ISSUES_OF_TASKS, tasks);
    }

    /** Ids of the specs linked to each task, in id order. */
    public Map<String, List<String>> specsOfTasks(Collection<String> tasks) {
        return idsRelatedTo(SPECS_OF_TASKS, tasks);
    }

    /** Ids of the criteria linked to each task, in id order. */
    public Map<String, List<String>> criteriaOfTasks(Collection<String> tasks) {
        return idsRelatedTo(CRITERIA_OF_TASKS, tasks);
    }

    /**
     * The relations of each issue, in the order of {@link #relationsOf}: a relation is listed with both of its issues
     * when both are asked, and with the asked one when only one is.
     */
    public Map<String, List<IssueRelation>> relationsOfIssues(Collection<String> issues) {
        Map<String, List<IssueRelation>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(issues)) {
            Set<String> asked = new HashSet<>(chunk);
            jdbc.sql(RELATIONS_OF_ISSUES).param("ids", chunk)
                    .query((rs, _) -> new IssueRelation(IssueId.of(rs.getString("a")), IssueId.of(rs.getString("b")),
                            CodeValue.of(rs.getString("kind")), ActorId.ofStored(rs.getString("created_by"))))
                    .list().forEach(relation -> {
                        if (asked.contains(relation.a().value())) {
                            out.computeIfAbsent(relation.a().value(), _ -> new ArrayList<>()).add(relation);
                        }
                        if (asked.contains(relation.b().value())) {
                            out.computeIfAbsent(relation.b().value(), _ -> new ArrayList<>()).add(relation);
                        }
                    });
        }
        return out;
    }

    /** The links of each criterion, in the order of {@link #linksOf}. */
    public Map<String, List<CriterionLink>> linksOfCriteria(Collection<String> criteria) {
        Map<String, List<CriterionLink>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(criteria)) {
            jdbc.sql("SELECT criterion_id, task_id, issue_id, spec_id, created_by FROM criterion_link "
                    + "WHERE criterion_id IN (:ids) ORDER BY criterion_id, link_key").param("ids", chunk)
                    .query((rs, _) -> criterionLink(rs)).list().forEach(link -> out
                            .computeIfAbsent(link.criterionId().value(), _ -> new ArrayList<>()).add(link));
        }
        return out;
    }
}
