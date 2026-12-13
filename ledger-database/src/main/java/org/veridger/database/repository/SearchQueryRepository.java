// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;

/**
 * Keyword search over issues, specs, tasks, architecture decision records and milestone criteria, newest first.
 */
@Repository
public class SearchQueryRepository {

    /** What is searched. */
    public enum Kind {
        ISSUE, SPEC, TASK, CRITERION, ADR
    }

    /**
     * The criteria; {@code project}, {@code allowedProjects}, and the time limits may be null, {@code excludeStatuses} are
     * state names. When {@code allowedProjects} is non-null, results are restricted to projects in that set (empty returns no
     * hits).
     */
    public record Filter(ProjectId project, Set<Kind> kinds, List<String> keywords, KeywordMatch match,
            Set<String> excludeStatuses, Instant createdFrom, Instant createdTo, Set<ProjectId> allowedProjects) {

        public Filter(ProjectId project, Set<Kind> kinds, List<String> keywords, KeywordMatch match,
                Set<String> excludeStatuses, Instant createdFrom, Instant createdTo) {
            this(project, kinds, keywords, match, excludeStatuses, createdFrom, createdTo, null);
        }

        public Filter {
            kinds = Collections.unmodifiableSortedSet(new TreeSet<>(kinds));
            keywords = List.copyOf(keywords);
            excludeStatuses = Collections.unmodifiableSortedSet(new TreeSet<>(excludeStatuses));
            if (allowedProjects != null) {
                TreeSet<ProjectId> sorted = new TreeSet<>(Comparator.comparing(ProjectId::value));
                sorted.addAll(allowedProjects);
                allowedProjects = Collections.unmodifiableSortedSet(sorted);
            }
        }
    }

    /** One found row. {@code createdAt} is null for a criterion. */
    public record Hit(Kind kind, String id, String projectId, String title, String state, Instant createdAt) {
    }

    /** Position after the last row of a page. */
    public record Position(Instant createdAt, Kind kind, String id) {
    }

    private static final Comparator<Hit> TIMED_ORDER = Comparator.comparing(Hit::createdAt, Comparator.reverseOrder())
            .thenComparing(Hit::id, Comparator.reverseOrder())
            .thenComparing(hit -> hit.kind().name(), Comparator.reverseOrder());

    private static final Comparator<Hit> CRITERION_ORDER = Comparator.comparing(Hit::id, Comparator.reverseOrder());

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public SearchQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    public KeysetPage<Hit> page(Filter filter, MaxRows maxRows, Position after) {
        return page(filter, maxRows, after, null);
    }

    public KeysetPage<Hit> page(Filter filter, MaxRows maxRows, Position after, String milestoneId) {
        if (milestoneId != null && filter.project() == null) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
        if (filter.allowedProjects() != null
                && (filter.allowedProjects().isEmpty()
                        || (filter.project() != null && !filter.allowedProjects().contains(filter.project())))) {
            return new KeysetPage<>(List.of(), false);
        }
        boolean timed = filter.createdFrom() != null || filter.createdTo() != null;
        boolean wantsTimed = filter.kinds().contains(Kind.ISSUE) || filter.kinds().contains(Kind.SPEC)
                || filter.kinds().contains(Kind.TASK) || filter.kinds().contains(Kind.ADR);
        boolean wantsCriterion = filter.kinds().contains(Kind.CRITERION) && !timed;
        if (!wantsTimed && !wantsCriterion) {
            return new KeysetPage<>(List.of(), false);
        }
        int limit = maxRows.value() + 1;
        List<Hit> fetched = new ArrayList<>();
        boolean beforeOrAtEpoch = after != null && !after.createdAt().isAfter(Instant.EPOCH);
        if (wantsTimed && !beforeOrAtEpoch) {
            fetched.addAll(fetchTimed(filter, limit, after, milestoneId));
        }
        int remaining = limit - fetched.size();
        if (wantsCriterion && remaining > 0) {
            fetched.addAll(fetchCriteria(filter, remaining, beforeOrAtEpoch ? after : null, milestoneId));
        }
        return KeysetPage.of(fetched, maxRows.value());
    }

    private List<Hit> fetchTimed(Filter filter, int limit, Position after, String milestoneId) {
        List<String> selects = new ArrayList<>();
        boolean hasAfter = after != null;
        if (filter.kinds().contains(Kind.ISSUE)) {
            selects.add(select(HistoryEntity.ISSUE, "title", "status", "created_at", "issue",
                    List.of("title", "symptom", "root_cause"), filter, hasAfter, milestoneId));
        }
        if (filter.kinds().contains(Kind.SPEC)) {
            selects.add(select(HistoryEntity.SPEC, "title", "status", "created_at", "spec",
                    List.of("title", "summary", "acceptance_criteria"), filter, hasAfter, milestoneId));
        }
        if (filter.kinds().contains(Kind.TASK)) {
            selects.add(select(HistoryEntity.TASK, "title", "state", "created_at", "task",
                    List.of("title", "purpose", "success_condition"), filter, hasAfter, milestoneId));
        }
        if (filter.kinds().contains(Kind.ADR)) {
            selects.add(select(HistoryEntity.ADR, "title", "status", "created_at", "adr",
                    List.of("title", "context_text", "decision_text", "alternatives", "consequences"), filter, hasAfter,
                    milestoneId));
        }
        StringBuilder sql = new StringBuilder("SELECT kind, id, project_id, title, state, created_at FROM (")
                .append(String.join(" UNION ALL ", selects)).append(") hits ORDER BY created_at DESC, id DESC, kind DESC");
        String limitedSql = sqlBuilder.applyLimit(sql.toString(), ":row_count");
        if (filter.project() == null && filter.allowedProjects() != null) {
            List<String> allowedIds = filter.allowedProjects().stream().map(ProjectId::value).sorted().toList();
            List<List<String>> chunks = InLists.chunks(allowedIds, Math.max(1, selects.size()));
            if (chunks.size() == 1) {
                return runTimed(limitedSql, filter, limit, after, milestoneId, chunks.getFirst());
            }
            List<Hit> merged = new ArrayList<>();
            for (List<String> chunk : chunks) {
                merged.addAll(runTimed(limitedSql, filter, limit, after, milestoneId, chunk));
            }
            merged.sort(TIMED_ORDER);
            return merged.size() > limit ? merged.subList(0, limit) : merged;
        }
        return runTimed(limitedSql, filter, limit, after, milestoneId, null);
    }

    private List<Hit> runTimed(String limitedSql, Filter filter, int limit, Position after, String milestoneId,
            List<String> allowedChunk) {
        JdbcClient.StatementSpec spec = bindCommon(
                jdbc.sql(limitedSql).param("row_count", limit), filter, milestoneId, allowedChunk);
        if (filter.createdFrom() != null) {
            spec = spec.param("from", UtcTime.toDb(filter.createdFrom()));
        }
        if (filter.createdTo() != null) {
            spec = spec.param("to", UtcTime.toDb(filter.createdTo()));
        }
        if (after != null) {
            spec = spec.param("after", UtcTime.toDb(after.createdAt())).param("afterId", after.id())
                    .param("afterKind", after.kind().name());
        }
        return spec.query((rs, n) -> mapHit(rs)).list();
    }

    private List<Hit> fetchCriteria(Filter filter, int limit, Position criterionAfter, String milestoneId) {
        StringBuilder sql = new StringBuilder(select(HistoryEntity.CRITERION, "criterion_text", "state", null,
                "milestone_criterion",
                List.of("criterion_text", "code", "goal_label", CriterionQueryRepository.MILESTONE_NAME),
                filter, criterionAfter != null, milestoneId));
        sql.append(" ORDER BY id DESC");
        String limitedSql = sqlBuilder.applyLimit(sql.toString(), ":row_count");
        if (filter.project() == null && filter.allowedProjects() != null) {
            List<String> allowedIds = filter.allowedProjects().stream().map(ProjectId::value).sorted().toList();
            List<List<String>> chunks = InLists.chunks(allowedIds);
            if (chunks.size() == 1) {
                return runCriteria(limitedSql, filter, limit, criterionAfter, milestoneId, chunks.getFirst());
            }
            List<Hit> merged = new ArrayList<>();
            for (List<String> chunk : chunks) {
                merged.addAll(runCriteria(limitedSql, filter, limit, criterionAfter, milestoneId, chunk));
            }
            merged.sort(CRITERION_ORDER);
            return merged.size() > limit ? merged.subList(0, limit) : merged;
        }
        return runCriteria(limitedSql, filter, limit, criterionAfter, milestoneId, null);
    }

    private List<Hit> runCriteria(String limitedSql, Filter filter, int limit, Position criterionAfter,
            String milestoneId, List<String> allowedChunk) {
        JdbcClient.StatementSpec spec = bindCommon(
                jdbc.sql(limitedSql).param("row_count", limit), filter, milestoneId, allowedChunk);
        if (criterionAfter != null) {
            spec = spec.param("afterId", criterionAfter.id()).param("afterKind", criterionAfter.kind().name());
        }
        return spec.query((rs, n) -> mapCriterionHit(rs)).list();
    }

    private static JdbcClient.StatementSpec bindCommon(JdbcClient.StatementSpec spec, Filter filter,
            String milestoneId, List<String> allowedChunk) {
        if (filter.project() != null) {
            spec = spec.param("project", filter.project().value());
        } else if (allowedChunk != null) {
            spec = spec.param("allowedProjects", allowedChunk);
        }
        spec = MilestoneRepository.bindItemFilter(spec, milestoneId);
        for (int i = 0; i < filter.keywords().size(); i++) {
            spec = spec.param("k" + i, LikePattern.contains(filter.keywords().get(i)));
        }
        int excluded = 0;
        for (String status : filter.excludeStatuses()) {
            spec = spec.param("x" + excluded++, status);
        }
        return spec;
    }

    private static Hit mapHit(java.sql.ResultSet rs) throws java.sql.SQLException {
        Kind kind = Kind.valueOf(rs.getString("kind"));
        Instant createdAt = UtcTime.read(rs, "created_at");
        return new Hit(kind, rs.getString("id"), rs.getString("project_id"), rs.getString("title"),
                rs.getString("state"), createdAt);
    }

    private static Hit mapCriterionHit(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Hit(Kind.CRITERION, rs.getString("id"), rs.getString("project_id"), rs.getString("title"),
                rs.getString("state"), null);
    }

    private static String select(HistoryEntity entity, String title, String state, String created, String table,
            List<String> textColumns, Filter filter, boolean withAfter, String milestoneId) {
        String kind = switch (entity) {
            case ISSUE -> "'ISSUE'";
            case SPEC -> "'SPEC'";
            case TASK -> "'TASK'";
            case CRITERION -> "'CRITERION'";
            case ADR -> "'ADR'";
            default -> throw new IllegalArgumentException("Unsupported search entity");
        };
        StringBuilder sql = new StringBuilder("SELECT ").append(kind).append(" AS kind, id, project_id, ")
                .append(title).append(" AS title, ").append(state).append(" AS state");
        if (created != null) {
            sql.append(", ").append(created).append(" AS created_at");
        }
        sql.append(" FROM ").append(table).append(" c WHERE 1 = 1");
        if (filter.project() != null) {
            sql.append(" AND project_id = :project");
        } else if (filter.allowedProjects() != null) {
            sql.append(" AND project_id IN (:allowedProjects)");
        }
        if (entity == HistoryEntity.CRITERION) {
            if (milestoneId != null) {
                sql.append(" AND c.milestone_id = :milestoneId");
            } else {
                sql.append(" AND ").append(MilestoneRepository.CRITERION_NOT_ARCHIVED);
            }
        } else {
            MilestoneRepository.appendItemFilter(sql, milestoneId, "id", entity);
        }
        if (!filter.keywords().isEmpty()) {
            List<String> terms = new ArrayList<>();
            for (int i = 0; i < filter.keywords().size(); i++) {
                List<String> columns = new ArrayList<>();
                for (String column : textColumns) {
                    columns.add("LOWER(" + column + ") LIKE LOWER(:k" + i + ") ESCAPE '\\'");
                }
                terms.add("(" + String.join(" OR ", columns) + ")");
            }
            sql.append(" AND (").append(String.join(filter.match() == KeywordMatch.ALL ? " AND " : " OR ", terms))
                    .append(")");
        }
        for (int i = 0; i < filter.excludeStatuses().size(); i++) {
            sql.append(" AND ").append(state).append(" <> :x").append(i);
        }
        if (entity != HistoryEntity.CRITERION) {
            if (filter.createdFrom() != null) {
                sql.append(" AND created_at >= :from");
            }
            if (filter.createdTo() != null) {
                sql.append(" AND created_at <= :to");
            }
        }
        if (withAfter) {
            if (entity == HistoryEntity.CRITERION) {
                sql.append(" AND (id < :afterId OR (id = :afterId AND ").append(kind).append(" < :afterKind))");
            } else {
                sql.append(" AND ").append(created).append(" <= :after AND (").append(created)
                        .append(" < :after OR (").append(created).append(" = :after AND (")
                        .append("id < :afterId OR (id = :afterId AND ").append(kind)
                        .append(" < :afterKind))))");
            }
        }
        return sql.toString();
    }
}
