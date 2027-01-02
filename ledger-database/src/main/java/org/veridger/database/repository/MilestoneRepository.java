// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneItemView;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;

/**
 * Unified milestones ({@code milestone}) and item memberships ({@code milestone_item}).
 */
@Repository
public class MilestoneRepository {

    /**
     * A milestone of a list. {@code sortOrder} orders the milestones of a project: a new milestone gets the largest value of its
     * project plus one, so a larger value is a later milestone unless an author moved it. A value of zero or below is the
     * temporary value of an upgraded milestone that {@code ledger-server-tool migrate} has not numbered yet; it sorts first.
     */
    public record Entry(String projectId, String id, String name, @Nullable String description, MilestoneStatus status,
            long sortOrder) {}

    /**
     * A milestone to be changed. {@code version} goes up by one with every change of its name, description, status or place; a
     * milestone that only gets another number because a different one moved keeps it.
     */
    public record Stored(String id, String name, @Nullable String description, MilestoneStatus status, long sortOrder,
            long version) {}

    /** A milestone as an item names it: its id and its current name. */
    public record Ref(String id, String name) {}

    /** The place of one milestone in the order of its project. */
    public record Placement(String id, String name, long sortOrder) {}

    /** One item of a milestone; {@code severity} is the code of the severity of an issue, and null for every other kind. */
    public record Item(String id, String title, String state, @Nullable String severity) {}

    /** The items from one place in the order of a milestone, and how many items the milestone has in that view. */
    public record ItemPage(List<Item> items, long total) {}

    /** An item of the project that may be linked to a milestone, and whether it is linked to it already. */
    public record LinkCandidate(String id, String title, String state, boolean linked) {}

    /**
     * The readiness of one milestone. {@code openEarlier} counts the open issues, specifications and tasks of the earlier
     * milestones of the project (a smaller sort order) that neither this milestone nor a later one holds: work that was left
     * behind.
     */
    public record Readiness(String id, String name, @Nullable String description, MilestoneStatus status,
            long openIssues, long totalIssues, long openSpecs, long totalSpecs, long openTasks, long totalTasks,
            long sortOrder, long testsUnmet, long testsTotal, long testsPassed, long unverifiedIssues, long unverifiedSpecs,
            long unverifiedTasks, long version, long openEarlier, long reportedIssues, long reportedSpecs,
            long reportedTasks) {

        /** This row with another number of unmet tests; what passed in the milestone itself stays. */
        public Readiness withTestsUnmet(long unmet) {
            return new Readiness(id, name, description, status, openIssues, totalIssues, openSpecs, totalSpecs, openTasks,
                    totalTasks, sortOrder, unmet, testsTotal, testsPassed, unverifiedIssues, unverifiedSpecs, unverifiedTasks, version,
                    openEarlier, reportedIssues, reportedSpecs, reportedTasks);
        }

        /** The items that were rejected, merged or cancelled, which count as done although nobody verified them. */
        public long closedUnverified() {
            return unverifiedIssues + unverifiedSpecs + unverifiedTasks;
        }
    }

    /** An open item that only earlier milestones hold; {@code entity} is the token of its kind. */
    public record OpenItem(String entity, String id, String title, String state) {}

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public MilestoneRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sql = sql;
    }

    private static final String LIST_ALL_SQL = "SELECT project_id, id, name, description, status, sort_order FROM milestone "
            + "WHERE project_id IN (:projects) ORDER BY project_id, sort_order";
    private static final String LIST_ACTIVE_SQL = "SELECT project_id, id, name, description, status, sort_order FROM milestone "
            + "WHERE project_id IN (:projects) AND status = :active ORDER BY project_id, sort_order";
    private static final String STORED_COLUMNS = "id, name, description, status, sort_order, version";

    /* The record that a membership {@code ref} names; at most one of the three joins finds it. */
    private static final String ITEM_JOINS = """
            LEFT JOIN issue i ON i.project_id = ref.project_id AND i.id = ref.item_id
                AND ref.item_kind = :issueKind
            LEFT JOIN spec s ON s.project_id = ref.project_id AND s.id = ref.item_id
                AND ref.item_kind = :specKind
            LEFT JOIN task t ON t.project_id = ref.project_id AND t.id = ref.item_id
                AND ref.item_kind = :taskKind
            """;

    /* What makes the record of ITEM_JOINS open. It is shared, so that the count and the list of open items agree. */
    private static final String OPEN_ITEM =
            "i.status NOT IN (:closedIssues) OR s.status NOT IN (:closedSpecs) OR t.state NOT IN (:closedTasks)";

    /* How the records of ITEM_JOINS count as a membership: open, done without being verified, or reported done. */
    private static final String ITEM_FLAGS = """
            CASE WHEN %1$s
                THEN 1 ELSE 0 END AS open_flag,
            CASE WHEN i.status IN (%2$s) OR s.status IN (%3$s) OR t.state IN (%4$s)
                THEN 1 ELSE 0 END AS unverified_flag,
            CASE WHEN i.status = %5$s OR s.status = %6$s OR t.state = %7$s
                THEN 1 ELSE 0 END AS reported_flag""".formatted(OPEN_ITEM,
            StateParameters.of(IssueStatus.NOT_AN_ISSUE, IssueStatus.MERGED), StateParameters.of(SpecStatus.CANCELLED),
            StateParameters.of(TaskState.CANCELLED),
            StateParameters.of(IssueStatus.RESOLVED), StateParameters.of(SpecStatus.COMPLETED),
            StateParameters.of(TaskState.COMPLETED));

    /* The counts of the memberships {@code r} of one milestone. */
    private static final String ITEM_COUNTS = """
            COUNT(CASE WHEN r.item_kind = %1$s AND r.open_flag = 1 THEN 1 END) AS open_issues,
            COUNT(CASE WHEN r.item_kind = %1$s THEN 1 END) AS total_issues,
            COUNT(CASE WHEN r.item_kind = %1$s AND r.unverified_flag = 1 THEN 1 END) AS unverified_issues,
            COUNT(CASE WHEN r.item_kind = %2$s AND r.open_flag = 1 THEN 1 END) AS open_specs,
            COUNT(CASE WHEN r.item_kind = %2$s THEN 1 END) AS total_specs,
            COUNT(CASE WHEN r.item_kind = %2$s AND r.unverified_flag = 1 THEN 1 END) AS unverified_specs,
            COUNT(CASE WHEN r.item_kind = %3$s AND r.open_flag = 1 THEN 1 END) AS open_tasks,
            COUNT(CASE WHEN r.item_kind = %3$s THEN 1 END) AS total_tasks,
            COUNT(CASE WHEN r.item_kind = %3$s AND r.unverified_flag = 1 THEN 1 END) AS unverified_tasks,
            COUNT(CASE WHEN r.item_kind = %1$s AND r.reported_flag = 1 THEN 1 END) AS reported_issues,
            COUNT(CASE WHEN r.item_kind = %2$s AND r.reported_flag = 1 THEN 1 END) AS reported_specs,
            COUNT(CASE WHEN r.item_kind = %3$s AND r.reported_flag = 1 THEN 1 END) AS reported_tasks""".formatted(
            StateParameters.token(HistoryEntity.ISSUE), StateParameters.token(HistoryEntity.SPEC),
            StateParameters.token(HistoryEntity.TASK));

    private static final String ITEM_KINDS = "ref.item_kind IN (%s, %s, %s)".formatted(
            StateParameters.token(HistoryEntity.ISSUE), StateParameters.token(HistoryEntity.SPEC),
            StateParameters.token(HistoryEntity.TASK));

    /* The linked test cases of a milestone {@code m} of a project whose test gate is on, and how many are not met. */
    private static final String TEST_COUNTS = """
            CASE WHEN COALESCE(atc.val_text, dtc.default_val) = %1$s AND COALESCE(atg.val_text, dtg.default_val) = %1$s
                 AND ts.milestone_id IS NOT NULL
                 THEN ts.member_count - ts.pass_count ELSE 0 END AS tests_unmet,
            CASE WHEN COALESCE(atc.val_text, dtc.default_val) = %1$s AND COALESCE(atg.val_text, dtg.default_val) = %1$s
                 AND ts.milestone_id IS NOT NULL
                 THEN ts.member_count ELSE 0 END AS tests_total""".formatted(StateParameters.ON);

    private static final String TEST_JOINS = """
            LEFT JOIN test_ms_summary ts ON ts.project_id = m.project_id AND ts.milestone_id = m.id
            LEFT JOIN project_attr atc ON atc.project_id = m.project_id AND atc.attr_name = %1$s
            LEFT JOIN project_attr_def dtc ON dtc.attr_name = %1$s
            LEFT JOIN project_attr atg ON atg.project_id = m.project_id AND atg.attr_name = %2$s
            LEFT JOIN project_attr_def dtg ON dtg.attr_name = %2$s
            """.formatted(StateParameters.flag(ProjectAttrDef.TEST_CASES), StateParameters.flag(ProjectAttrDef.TEST_GATE));

    /* The columns of a readiness row, of a milestone {@code m} and the counts {@code c} of its memberships. */
    private static final String READINESS_COLUMNS = """
            SELECT m.project_id, m.id, m.name, m.description, m.status, m.sort_order, m.version,
                   COALESCE(c.open_issues, 0) AS open_issues, COALESCE(c.total_issues, 0) AS total_issues,
                   COALESCE(c.open_specs, 0) AS open_specs, COALESCE(c.total_specs, 0) AS total_specs,
                   COALESCE(c.open_tasks, 0) AS open_tasks, COALESCE(c.total_tasks, 0) AS total_tasks,
                   COALESCE(c.unverified_issues, 0) AS unverified_issues,
                   COALESCE(c.unverified_specs, 0) AS unverified_specs,
                   COALESCE(c.unverified_tasks, 0) AS unverified_tasks,
                   COALESCE(c.reported_issues, 0) AS reported_issues,
                   COALESCE(c.reported_specs, 0) AS reported_specs,
                   COALESCE(c.reported_tasks, 0) AS reported_tasks,
            """ + TEST_COUNTS;

    /*
     * The items of the milestones are read once. open_earlier: an open item is left behind for every milestone after the last one
     * that holds it, so each open item is counted once, at the last milestone that holds it (any status), and these counts are
     * summed over the milestones that come before each one.
     */
    private static final String READINESS_PREFIX = READINESS_COLUMNS + """
            ,
                   COALESCE(c.open_earlier, 0) AS open_earlier
            FROM milestone m
            LEFT JOIN (
                SELECT om.project_id, om.id AS milestone_id,
                       a.open_issues, a.total_issues, a.unverified_issues, a.open_specs, a.total_specs, a.unverified_specs,
                       a.open_tasks, a.total_tasks, a.unverified_tasks,
                       a.reported_issues, a.reported_specs, a.reported_tasks,
                       SUM(a.last_open_n) OVER (PARTITION BY om.project_id ORDER BY om.sort_order
                           ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS open_earlier
                FROM milestone om
                LEFT JOIN (
                    SELECT r.milestone_id,
                           %1$s,
                           COUNT(CASE WHEN r.open_flag = 1 AND r.sort_order = r.last_sort_order THEN 1 END) AS last_open_n
                    FROM (
                        SELECT ref.milestone_id, ref.item_kind, h.sort_order,
                               %2$s,
                               MAX(h.sort_order) OVER (PARTITION BY ref.project_id, ref.item_kind, ref.item_id)
                                   AS last_sort_order
                        FROM milestone_item ref
                        JOIN milestone h ON h.project_id = ref.project_id AND h.id = ref.milestone_id
                        %3$s
                        WHERE ref.project_id IN (:projects) AND %4$s
                            AND (i.id IS NOT NULL OR s.id IS NOT NULL OR t.id IS NOT NULL)
                    ) r
                    GROUP BY r.milestone_id
                ) a ON a.milestone_id = om.id
                WHERE om.project_id IN (:projects)
            ) c ON c.project_id = m.project_id AND c.milestone_id = m.id
            %5$s
            WHERE m.project_id IN (:projects)""".formatted(ITEM_COUNTS, ITEM_FLAGS, ITEM_JOINS, ITEM_KINDS, TEST_JOINS);
    private static final String READINESS_ALL_SQL = READINESS_PREFIX + " ORDER BY m.project_id, m.sort_order";
    private static final String READINESS_ACTIVE_SQL = READINESS_PREFIX
            + " AND m.status = :active ORDER BY m.project_id, m.sort_order";

    /*
     * The same row of one milestone. Its counts read its own memberships. open_earlier reads those of the earlier milestones:
     * an open item is counted at the last of these that holds it, unless a later milestone holds it as well.
     */
    private static final String READINESS_ONE_SQL = READINESS_COLUMNS + """
            ,
                   (SELECT COUNT(*)
                    FROM milestone h
                    JOIN milestone_item ref ON ref.project_id = h.project_id AND ref.milestone_id = h.id
                    %3$s
                    WHERE h.project_id = :project AND h.sort_order < m.sort_order AND %4$s
                        AND (%6$s) AND NOT EXISTS (SELECT 1 FROM milestone_item kept
                            JOIN milestone k ON k.project_id = kept.project_id AND k.id = kept.milestone_id
                            WHERE kept.project_id = ref.project_id AND kept.item_kind = ref.item_kind
                                AND kept.item_id = ref.item_id AND k.sort_order > h.sort_order)) AS open_earlier
            FROM milestone m
            LEFT JOIN (
                SELECT r.milestone_id,
                       %1$s
                FROM (
                    SELECT ref.milestone_id, ref.item_kind,
                           %2$s
                    FROM milestone_item ref
                    %3$s
                    WHERE ref.project_id = :project AND ref.milestone_id = :milestone AND %4$s
                        AND (i.id IS NOT NULL OR s.id IS NOT NULL OR t.id IS NOT NULL)
                ) r
                GROUP BY r.milestone_id
            ) c ON c.milestone_id = m.id
            %5$s
            WHERE m.project_id = :project AND m.id = :milestone"""
            .formatted(ITEM_COUNTS, ITEM_FLAGS, ITEM_JOINS, ITEM_KINDS, TEST_JOINS, OPEN_ITEM);

    /*
     * The items that open_earlier of one milestone counts, with the oldest holder first. It starts at the earlier milestones,
     * so only their memberships are read. An item that the milestone or a later one holds as well is not left behind.
     */
    private static final String OPEN_EARLIER_SQL = """
            SELECT ref.item_kind, ref.item_id, COALESCE(i.title, s.title, t.title) AS title,
                   COALESCE(i.status, s.status, t.state) AS state, h.name AS milestone_name
            FROM milestone h
            JOIN milestone_item ref ON ref.project_id = h.project_id AND ref.milestone_id = h.id
            """ + ITEM_JOINS + """
            WHERE h.project_id = :project AND h.sort_order < :sortOrder
                AND ref.item_kind IN (:issueKind, :specKind, :taskKind)
                AND (""" + OPEN_ITEM + """
                ) AND NOT EXISTS (SELECT 1 FROM milestone_item kept
                    JOIN milestone k ON k.project_id = kept.project_id AND k.id = kept.milestone_id
                    WHERE kept.project_id = ref.project_id AND kept.item_kind = ref.item_kind
                        AND kept.item_id = ref.item_id AND k.sort_order >= :sortOrder)
            ORDER BY h.sort_order, CASE ref.item_kind WHEN :issueKind THEN 1 WHEN :specKind THEN 2 ELSE 3 END,
                ref.item_id""";

    /** The milestones of {@code projects}, each project's in its sort order (the earliest first). */
    public List<Entry> list(@Nullable Collection<String> projects, boolean includeInactive) {
        if (projects == null || projects.isEmpty()) {
            return List.of();
        }
        String query = includeInactive ? LIST_ALL_SQL : LIST_ACTIVE_SQL;
        List<Entry> out = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(projects)) {
            out.addAll(jdbc.sql(query).param("projects", chunk).param("active", MilestoneStatus.ACTIVE.token())
                    .query((rs, _) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), MilestoneStatus.valueOf(rs.getString(5)), rs.getLong(6)))
                    .list());
        }
        return out;
    }

    public List<Readiness> readiness(String project, boolean includeInactive) {
        return readinessForProjects(List.of(project), includeInactive).getOrDefault(project, List.of());
    }

    /**
     * Aggregated blocker and release-gate readiness metrics for all matching milestones across {@code projects}, each
     * project's in its sort order (the earliest first).
     */
    public Map<String, List<Readiness>> readinessForProjects(@Nullable Collection<String> projects,
            boolean includeInactive) {
        if (projects == null || projects.isEmpty()) {
            return Map.of();
        }
        String query = includeInactive ? READINESS_ALL_SQL : READINESS_ACTIVE_SQL;
        Map<String, List<Readiness>> out = new LinkedHashMap<>();
        // READINESS_PREFIX binds :projects three times, so chunk size accounts for all three occurrences.
        for (List<String> chunk : InLists.chunks(projects, 3)) {
            ofItems(query).param("projects", chunk).param("active", MilestoneStatus.ACTIVE.token())
                    .query((rs, _) -> Map.entry(rs.getString("project_id"), readinessRow(rs)))
                    .list()
                    .forEach(entry -> out.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
    }

    /** The row of {@link #readiness} of one milestone, without the items of the milestones after it; empty when none. */
    public Optional<Readiness> readinessOf(String project, String milestoneId) {
        return ofItems(READINESS_ONE_SQL).param("project", project).param("milestone", milestoneId)
                .query((rs, _) -> readinessRow(rs)).optional();
    }

    private static Readiness readinessRow(ResultSet rs) throws SQLException {
        return new Readiness(rs.getString("id"), rs.getString("name"), rs.getString("description"),
                MilestoneStatus.valueOf(rs.getString("status")),
                rs.getLong("open_issues"), rs.getLong("total_issues"),
                rs.getLong("open_specs"), rs.getLong("total_specs"),
                rs.getLong("open_tasks"), rs.getLong("total_tasks"),
                rs.getLong("sort_order"), rs.getLong("tests_unmet"),
                rs.getLong("tests_total"), rs.getLong("tests_total") - rs.getLong("tests_unmet"), rs.getLong("unverified_issues"),
                rs.getLong("unverified_specs"), rs.getLong("unverified_tasks"),
                rs.getLong("version"), rs.getLong("open_earlier"), rs.getLong("reported_issues"),
                rs.getLong("reported_specs"), rs.getLong("reported_tasks"));
    }

    /**
     * The open items of the milestones before {@code sortOrder} that no milestone from that place on holds: those of the oldest
     * milestone first, then issues, specifications and tasks, each by id. Each item comes with the names of the milestones that
     * hold it, the oldest first. One statement reads both, so an item that leaves its milestones meanwhile is never listed
     * without them.
     */
    public Map<OpenItem, List<String>> openEarlierItems(String project, long sortOrder) {
        Map<OpenItem, List<String>> items = new LinkedHashMap<>();
        // no milestone from sortOrder on holds a listed item, so the rows of an item are all the milestones that hold it
        ofItems(OPEN_EARLIER_SQL).param("project", project).param("sortOrder", sortOrder)
                .query(rs -> {
                    items.computeIfAbsent(new OpenItem(rs.getString("item_kind"), rs.getString("item_id"),
                                    rs.getString("title"), rs.getString("state")), _ -> new ArrayList<>())
                            .add(rs.getString("milestone_name"));
                });
        return items;
    }

    /** A statement with ITEM_JOINS and OPEN_ITEM, and the kinds and states that these name. */
    private JdbcClient.StatementSpec ofItems(String sql) {
        return jdbc.sql(sql).param("issueKind", HistoryEntity.ISSUE.token()).param("specKind", HistoryEntity.SPEC.token())
                .param("taskKind", HistoryEntity.TASK.token())
                .param("closedIssues", names(IssueStatus.CLOSED.toArray(IssueStatus[]::new)))
                .param("closedSpecs", names(SpecStatus.CLOSED.toArray(SpecStatus[]::new)))
                .param("closedTasks", names(TaskState.CLOSED.toArray(TaskState[]::new)));
    }

    private static List<String> names(Enum<?>... constants) {
        return Arrays.stream(constants).map(Enum::name).toList();
    }

    public Map<String, List<String>> namesForItems(String project, HistoryEntity kind,
            @Nullable Collection<String> ids) {
        return refsForItems(project, kind, ids).entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey, e -> e.getValue().stream().map(Ref::name).toList()));
    }

    /** The milestones (id and current name, by name) that hold each item of {@code ids} of the project. */
    public Map<String, List<Ref>> refsForItems(String project, HistoryEntity kind, @Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        requireLinkableKind(kind);
        Map<String, List<Ref>> out = new HashMap<>();
        String kindToken = kind.token();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("""
                    SELECT mi.item_id, m.id, m.name FROM milestone m
                    JOIN milestone_item mi ON mi.project_id = m.project_id AND mi.milestone_id = m.id
                    WHERE mi.project_id = :project AND mi.item_kind = :kind AND mi.item_id IN (:ids)
                    ORDER BY m.name
                    """).param("project", project).param("kind", kindToken).param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), new Ref(rs.getString(2), rs.getString(3))))
                    .list().forEach(entry -> out.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
    }

    public List<Stored> milestonesForItem(String project, HistoryEntity kind, String item) {
        requireLinkableKind(kind);
        return jdbc.sql("""
                SELECT m.id, m.name, m.description, m.status, m.sort_order, m.version FROM milestone m
                JOIN milestone_item ref ON ref.project_id = m.project_id AND ref.milestone_id = m.id
                WHERE ref.project_id = :project AND ref.item_kind = :kind AND ref.item_id = :item
                ORDER BY m.name
                """).param("project", project).param("kind", kind.token()).param("item", item)
                .query((rs, _) -> mapStored(rs)).list();
    }

    /**
     * Returns milestones linked to each item ID in {@code ids}, ordered by milestone name.
     */
    public Map<String, List<Stored>> milestonesForItems(String project, HistoryEntity kind,
            @Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        requireLinkableKind(kind);
        Map<String, List<Stored>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("""
                    SELECT ref.item_id, m.id, m.name, m.description, m.status, m.sort_order, m.version FROM milestone m
                    JOIN milestone_item ref ON ref.project_id = m.project_id AND ref.milestone_id = m.id
                    WHERE ref.project_id = :project AND ref.item_kind = :kind AND ref.item_id IN (:ids)
                    ORDER BY ref.item_id, m.name
                    """).param("project", project).param("kind", kind.token()).param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), mapStored(rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5), rs.getLong(6), rs.getLong(7))))
                    .list().forEach(entry -> out.computeIfAbsent(entry.getKey(), _ -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out;
    }

    public Optional<Stored> find(String project, String name) {
        return jdbc.sql("SELECT " + STORED_COLUMNS + " FROM milestone WHERE project_id = :project AND name = :name")
                .param("project", project).param("name", name)
                .query((rs, _) -> mapStored(rs)).optional();
    }

    /** The current names of the milestones of {@code ids} (by id); an id without a milestone is left out. */
    public Map<String, String> names(Collection<String> ids) {
        Map<String, String> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("SELECT id, name FROM milestone WHERE id IN (:ids)").param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2))).list()
                    .forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        }
        return out;
    }

    /** The projects that have at least one milestone, in the order of their ids. */
    public List<String> projectsWithMilestones() {
        return jdbc.sql("SELECT DISTINCT project_id FROM milestone ORDER BY project_id")
                .query((rs, _) -> rs.getString(1)).list();
    }

    public Optional<Stored> findById(String project, String id) {
        return jdbc.sql("SELECT " + STORED_COLUMNS + " FROM milestone WHERE project_id = :project AND id = :id")
                .param("project", project).param("id", id)
                .query((rs, _) -> mapStored(rs)).optional();
    }

    /**
     * Adds an ACTIVE milestone after every other milestone of its project: its sort order is the largest of the project plus one
     * (1 when the project has none above zero), read and written by one statement. Two additions to one project must not run
     * at once: every caller pins the project first (Tier 1), so the second reads the largest value the first committed; the
     * unique key {@code (project_id, sort_order)} refuses a caller that did not ({@code DuplicateKeyException}).
     *
     * @return the sort order the milestone got
     */
    public long insert(String project, String id, String name, @Nullable String description) {
        jdbc.sql("""
                INSERT INTO milestone (project_id, id, name, description, status, sort_order)
                SELECT :project, :id, :name, :description, :active, COALESCE(MAX(CASE WHEN m.sort_order > 0
                  THEN m.sort_order END), 0) + 1
                FROM milestone m WHERE m.project_id = :project
                """).param("project", project).param("id", id).param("name", name)
                .param("description", description).param("active", MilestoneStatus.ACTIVE.token()).update();
        return jdbc.sql("SELECT sort_order FROM milestone WHERE project_id = :project AND id = :id")
                .param("project", project).param("id", id).query(Long.class).single();
    }

    /**
     * Writes the name and description of the milestone and makes its version one higher: one row.
     */
    public void update(String project, String id, String name, @Nullable String description) {
        jdbc.sql("""
                UPDATE milestone SET name = :name, description = :description, version = version + 1
                WHERE project_id = :project AND id = :id
                """).param("project", project).param("id", id).param("name", name)
                .param("description", description).update();
    }

    /** The milestones of {@code project} in their sort order, the earliest first (ties, which the key forbids, by id). */
    public List<Placement> placements(String project) {
        return jdbc.sql("SELECT id, name, sort_order FROM milestone WHERE project_id = :project ORDER BY sort_order, id")
                .param("project", project)
                .query((rs, _) -> new Placement(rs.getString(1), rs.getString(2), rs.getLong(3))).list();
    }

    /**
     * Gives the milestones of {@code project} the sort orders of {@code order} (milestone id to its new value; the values are
     * above zero and distinct, and differ from the value of every milestone not in {@code order}). The unique key is checked
     * after each statement, so a row cannot simply take the value another row still holds: the rows are moved in two steps,
     * first below the lowest value of the project ({@code floor - value}, distinct and held by no row, also when temporary
     * values of an upgrade are left), then to their new value, which no row holds any more. The caller holds the project pin
     * (Tier 1), so no other change of the project's order runs in between. No version changes: most of the rows only make room
     * for the one that was moved, whose version {@link #raiseVersion} makes higher.
     *
     * @return the number of milestones whose value was written
     */
    public int renumber(String project, Map<String, Long> order) {
        if (order.isEmpty()) {
            return 0;
        }
        long floor = Math.min(0L, jdbc.sql("SELECT COALESCE(MIN(sort_order), 0) FROM milestone WHERE project_id = :project")
                .param("project", project).query(Long.class).single());
        String step = "UPDATE milestone SET sort_order = :value WHERE project_id = :project AND id = :id";
        for (var entry : order.entrySet()) {
            jdbc.sql(step).param("value", floor - entry.getValue()).param("project", project)
                    .param("id", entry.getKey()).update();
        }
        int changed = 0;
        for (var entry : order.entrySet()) {
            changed += jdbc.sql(step).param("value", entry.getValue()).param("project", project)
                    .param("id", entry.getKey()).update();
        }
        return changed;
    }

    /** Makes the version of a milestone that was moved in the order of its project one higher. */
    public void raiseVersion(String project, String id) {
        jdbc.sql("UPDATE milestone SET version = version + 1 WHERE project_id = :project AND id = :id")
                .param("project", project).param("id", id).update();
    }

    /** The projects with a milestone that is not numbered yet (a sort order of zero or below), in the order of their ids. */
    public List<String> projectsToNumber() {
        return jdbc.sql("SELECT DISTINCT project_id FROM milestone WHERE sort_order <= 0 ORDER BY project_id")
                .query((rs, _) -> rs.getString(1)).list();
    }

    /** Writes the status of the milestone and makes its version one higher; a milestone that has that status is left alone. */
    public boolean updateStatus(String project, String id, MilestoneStatus status) {
        return jdbc.sql("""
                UPDATE milestone SET status = :status, version = version + 1
                WHERE project_id = :project AND id = :id AND status <> :status
                """).param("project", project).param("id", id).param("status", status.name()).update() != 0;
    }

    public boolean linkItem(String project, HistoryEntity entity, String item, String milestoneId) {
        requireLinkableKind(entity);
        return jdbc.sql("""
                INSERT INTO milestone_item (project_id, item_kind, item_id, milestone_id)
                SELECT m.project_id, :kind, :item, m.id
                FROM milestone m
                WHERE m.project_id = :project AND m.id = :milestoneId
                  AND NOT EXISTS (
                    SELECT 1 FROM milestone_item ref
                    WHERE ref.project_id = m.project_id AND ref.item_kind = :kind
                      AND ref.item_id = :item AND ref.milestone_id = m.id
                  )
                """).param("project", project).param("kind", entity.token()).param("item", item)
                .param("milestoneId", milestoneId).update() != 0;
    }

    public boolean unlinkItem(String project, HistoryEntity entity, String item, String milestoneId) {
        requireLinkableKind(entity);
        return jdbc.sql("""
                DELETE FROM milestone_item
                WHERE project_id = :project AND item_kind = :kind AND item_id = :item AND milestone_id = :milestoneId
                """).param("project", project).param("kind", entity.token()).param("item", item)
                .param("milestoneId", milestoneId).update() != 0;
    }

    /** The states that count as done, and those of them that nobody verified. */
    private record DoneStates(String done, String unverified) {}

    private static DoneStates doneStates(HistoryEntity kind) {
        return switch (kind) {
            case ISSUE -> new DoneStates(
                    StateParameters.of(IssueStatus.CLOSED.toArray(IssueStatus[]::new)),
                    StateParameters.of(IssueStatus.NOT_AN_ISSUE, IssueStatus.MERGED));
            case SPEC -> new DoneStates(StateParameters.of(SpecStatus.CLOSED.toArray(SpecStatus[]::new)),
                    StateParameters.of(SpecStatus.CANCELLED));
            case TASK -> new DoneStates(StateParameters.of(TaskState.CLOSED.toArray(TaskState[]::new)),
                    StateParameters.of(TaskState.CANCELLED));
            default -> throw new IllegalArgumentException("Unsupported milestone item: " + kind);
        };
    }

    /**
     * Every item of {@code kind} of each of {@code milestoneIds}, by milestone, each list in the order of {@link #itemPage}. The
     * number of statements does not grow with the number of milestones; a milestone without such an item is left out.
     */
    public Map<String, List<Item>> itemsOf(String project, Collection<String> milestoneIds, HistoryEntity kind) {
        String query = statementOf(ITEMS_OF, kind);
        Map<String, List<Item>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(milestoneIds)) {
            jdbc.sql(query).param("project", project).param("milestoneIds", chunk).param("kind", kind.token())
                    .param("severityGroup", CodeGroup.ISSUE_SEVERITY.token())
                    .query(rs -> {
                        out.computeIfAbsent(rs.getString(1), _ -> new ArrayList<>())
                                .add(new Item(rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)));
                    });
        }
        return out;
    }

    /* Each shape of a statement is made once, from no value of a caller, so that none is assembled when it runs. */
    private static final Map<HistoryEntity, String> ITEMS_OF = Stream
            .of(HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK)
            .collect(Collectors.toUnmodifiableMap(Function.identity(), MilestoneRepository::itemsOfStatement));

    private static final Map<HistoryEntity, String> LINK_CANDIDATES = Stream
            .of(HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK, HistoryEntity.ADR)
            .collect(Collectors.toUnmodifiableMap(Function.identity(), MilestoneRepository::linkCandidatesStatement));

    /** What one page of the items of a milestone asks for. */
    private record PageShape(HistoryEntity kind, MilestoneItemView view, boolean containing) {
    }

    private static final Map<PageShape, String> ITEM_PAGES = ITEMS_OF.keySet().stream()
            .flatMap(kind -> Arrays.stream(MilestoneItemView.values()).flatMap(view -> Stream.of(false, true)
                    .map(containing -> new PageShape(kind, view, containing))))
            .collect(Collectors.toUnmodifiableMap(Function.identity(), MilestoneRepository::itemPageStatement));

    private static <K> String statementOf(Map<K, String> statements, K shape) {
        String statement = statements.get(shape);
        if (statement == null) {
            throw new IllegalArgumentException("Unsupported milestone item: " + shape);
        }
        return statement;
    }

    private static String itemsOfStatement(HistoryEntity kind) {
        boolean issue = kind == HistoryEntity.ISSUE;
        return "SELECT ref.milestone_id, item.id, item.title, item." + stateColumn(kind) + ", "
                + severityColumn(issue) + " FROM milestone_item ref JOIN " + kind.token()
                + " item ON item.project_id = ref.project_id AND item.id = ref.item_id " + severityJoin(issue)
                + "WHERE ref.project_id = :project AND ref.milestone_id IN (:milestoneIds) AND ref.item_kind = :kind "
                + "ORDER BY ref.milestone_id, " + itemOrder(kind, doneStates(kind));
    }

    private static String itemPageStatement(PageShape shape) {
        HistoryEntity kind = shape.kind();
        DoneStates states = doneStates(kind);
        boolean issue = kind == HistoryEntity.ISSUE;
        String state = "item." + stateColumn(kind);
        String shown = switch (shape.view()) {
            case OPEN -> " AND " + state + " NOT IN (" + states.done() + ")";
            case UNVERIFIED -> " AND " + state + " IN (" + states.unverified() + ")";
            case ALL -> "";
        };
        String containing = shape.containing() ? " AND (LOWER(item.id) LIKE LOWER(:contains) ESCAPE '\\' "
                + "OR LOWER(item.title) LIKE LOWER(:contains) ESCAPE '\\')" : "";
        return "SELECT p.id, p.title, p.item_state, p.severity, p.total_n FROM (SELECT item.id, item.title, "
                + state + " AS item_state, " + severityColumn(issue) + " AS severity, "
                + "COUNT(*) OVER () AS total_n, ROW_NUMBER() OVER (ORDER BY " + itemOrder(kind, states) + ") AS place_n "
                + "FROM milestone_item ref JOIN " + kind.token()
                + " item ON item.project_id = ref.project_id AND item.id = ref.item_id " + severityJoin(issue)
                + "WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId AND ref.item_kind = :kind"
                + shown + containing + ") p WHERE p.place_n > :skipped AND p.place_n <= :through ORDER BY p.place_n";
    }

    private static String linkCandidatesStatement(HistoryEntity kind) {
        return """
                SELECT item.id, item.title, item.%s, CASE WHEN EXISTS (SELECT 1 FROM milestone_item ref
                    WHERE ref.project_id = item.project_id AND ref.milestone_id = :milestoneId AND ref.item_kind = :kind
                      AND ref.item_id = item.id) THEN 1 ELSE 0 END AS linked_flag
                FROM %s item
                WHERE item.project_id = :project
                  AND (LOWER(item.id) LIKE LOWER(:contains) ESCAPE '\\' OR LOWER(item.title) LIKE LOWER(:contains) ESCAPE '\\')
                ORDER BY linked_flag, LENGTH(item.id) DESC, item.id DESC"""
                .formatted(stateColumn(kind), kind.token());
    }

    private static String stateColumn(HistoryEntity kind) {
        return kind == HistoryEntity.TASK ? "state" : "status";
    }

    private static String severityColumn(boolean issue) {
        return issue ? "item.severity" : "CAST(NULL AS VARCHAR(32))";
    }

    private static String severityJoin(boolean issue) {
        return issue ? "LEFT JOIN common_code sev ON sev.code_group = :severityGroup AND sev.code = item.severity " : "";
    }

    /** Open items first, the issues among them the most severe first, then by id. */
    private static String itemOrder(HistoryEntity kind, DoneStates states) {
        return "CASE WHEN item." + stateColumn(kind) + " IN (" + states.done() + ") THEN 1 ELSE 0 END, "
                + (kind == HistoryEntity.ISSUE ? "sev.sort_order, " : "") + "LENGTH(item.id), item.id";
    }

    /**
     * The items of {@code kind} of a milestone that {@code view} shows and whose id or title contains {@code contains} (null:
     * every one), after the first {@code skipped} of them, at most {@code limit}: the open ones first, then (issues) the most
     * severe first, then by id. The items of the milestone are numbered and counted in one read, which holds no more rows than
     * the milestone has items of the kind.
     */
    public ItemPage itemPage(String project, String milestoneId, HistoryEntity kind, MilestoneItemView view,
            @Nullable String contains, long skipped, int limit) {
        String query = statementOf(ITEM_PAGES, new PageShape(kind, view, contains != null));
        var statement = jdbc.sql(query).param("project", project).param("milestoneId", milestoneId)
                .param("kind", kind.token()).param("severityGroup", CodeGroup.ISSUE_SEVERITY.token())
                .param("skipped", skipped).param("through", skipped + limit);
        if (contains != null) {
            statement = statement.param("contains", LikePattern.contains(contains));
        }
        List<Map.Entry<Item, Long>> found = statement.query((rs, _) -> Map.entry(new Item(rs.getString(1), rs.getString(2),
                rs.getString(3), rs.getString(4)), rs.getLong(5))).list();
        return new ItemPage(found.stream().map(Map.Entry::getKey).toList(), found.isEmpty() ? 0 : found.getFirst().getValue());
    }

    /**
     * The items of {@code kind} of the project whose id or title contains {@code contains}, at most {@code limit}: those
     * that the milestone does not hold yet first, then the newest id first.
     */
    public List<LinkCandidate> linkCandidates(String project, String milestoneId, HistoryEntity kind, String contains,
            int limit) {
        String query = statementOf(LINK_CANDIDATES, kind);
        return jdbc.sql(sql.applyLimit(query, ":row_count")).param("project", project).param("milestoneId", milestoneId)
                .param("kind", kind.token()).param("contains", LikePattern.contains(contains)).param("row_count", limit)
                .query((rs, _) -> new LinkCandidate(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4) == 1))
                .list();
    }

    /**
     * Adds the milestone item filter predicate for issue, spec, task or decision record queries; the statement binds the
     * parameters of {@link StateParameters}.
     */
    static void appendItemFilter(StringBuilder sql, @Nullable String milestoneId, HistoryEntity kind) {
        if (milestoneId != null) {
            requireLinkableKind(kind);
            sql.append(" AND id IN (SELECT item_id FROM milestone_item WHERE project_id = :project AND item_kind = ")
                    .append(StateParameters.token(kind)).append(" AND milestone_id = :milestoneId)");
        }
    }

    static JdbcClient.StatementSpec bindItemFilter(JdbcClient.StatementSpec stmt, @Nullable String milestoneId) {
        return milestoneId == null ? stmt : stmt.param("milestoneId", milestoneId);
    }

    private static void requireLinkableKind(HistoryEntity kind) {
        if (kind != HistoryEntity.ISSUE && kind != HistoryEntity.SPEC && kind != HistoryEntity.TASK
                && kind != HistoryEntity.ADR) {
            throw new IllegalArgumentException("Unsupported milestone item: " + kind);
        }
    }

    private static Stored mapStored(java.sql.ResultSet rs) throws java.sql.SQLException {
        return mapStored(rs.getString("id"), rs.getString("name"), rs.getString("description"),
                rs.getString("status"), rs.getLong("sort_order"), rs.getLong("version"));
    }

    private static Stored mapStored(String id, String name, @Nullable String description, String status,
            long sortOrder, long version) {
        return new Stored(id, name, description, MilestoneStatus.valueOf(status), sortOrder, version);
    }
}
