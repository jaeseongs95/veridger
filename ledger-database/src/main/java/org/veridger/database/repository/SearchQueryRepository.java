// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;

/**
 * Keyword search over issues, specs, tasks and architecture decision records, newest first.
 */
@Repository
public class SearchQueryRepository {

    /** What is searched. */
    public enum Kind {
        ISSUE, SPEC, TASK, ADR
    }

    /**
     * The criteria; {@code project}, {@code allowedProjects}, and the time limits may be null, {@code excludeStatuses} are
     * state names. When {@code allowedProjects} is non-null, results are restricted to projects in that set (empty returns no
     * hits).
     */
    public record Filter(@Nullable ProjectId project, Set<Kind> kinds, List<String> keywords, KeywordMatch match,
            Set<String> excludeStatuses, @Nullable Instant createdFrom, @Nullable Instant createdTo,
            @Nullable Set<ProjectId> allowedProjects) {

        public static Filter of(@Nullable ProjectId project, Set<Kind> kinds, List<String> keywords, KeywordMatch match,
                Set<String> excludeStatuses, @Nullable Instant createdFrom, @Nullable Instant createdTo) {
            return new Filter(project, kinds, keywords, match, excludeStatuses, createdFrom, createdTo, null);
        }

        public Filter {
            kinds = Collections.unmodifiableSortedSet(new TreeSet<>(kinds));
            keywords = keywords.stream().distinct().toList();
            excludeStatuses = Collections.unmodifiableSortedSet(new TreeSet<>(excludeStatuses));
            if (allowedProjects != null) {
                TreeSet<ProjectId> sorted = new TreeSet<>(Comparator.comparing(ProjectId::value));
                sorted.addAll(allowedProjects);
                allowedProjects = Collections.unmodifiableSortedSet(sorted);
            }
        }

        private Filter withKeywords(List<String> some) {
            return new Filter(project, kinds, some, match, excludeStatuses, createdFrom, createdTo, allowedProjects);
        }
    }

    /** One found row. */
    public record Hit(Kind kind, String id, String projectId, String title, String state, Instant createdAt) {

        private Object key() {
            return List.of(kind, id);
        }
    }

    /** Position after the last row of a page. */
    public record Position(Instant createdAt, Kind kind, String id) {
    }

    private static final Comparator<Hit> TIMED_ORDER = Comparator
            .comparing(Hit::createdAt, Comparator.reverseOrder())
            .thenComparing(Hit::id, Comparator.reverseOrder())
            .thenComparing(hit -> hit.kind().name(), Comparator.reverseOrder());

    /** How often one statement over every table names a keyword: once for each text column. */
    private static final int KEYWORD_BINDINGS = 14;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public SearchQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    public KeysetPage<Hit> page(Filter filter, MaxRows maxRows, @Nullable Position after) {
        return page(filter, maxRows, after, null);
    }

    public KeysetPage<Hit> page(Filter filter, MaxRows maxRows, @Nullable Position after,
            @Nullable String milestoneId) {
        if (milestoneId != null && filter.project() == null) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
        if (ProjectScope.excludesAll(filter.project(), filter.allowedProjects())) {
            return new KeysetPage<>(List.of(), false);
        }
        if (filter.kinds().isEmpty()) {
            return new KeysetPage<>(List.of(), false);
        }
        return KeysetPage.of(fetch(filter, maxRows.value() + 1, after, milestoneId), maxRows.value());
    }

    /** The first rows; keywords that are too many for one statement are read in chunks. */
    private List<Hit> fetch(Filter filter, int limit, @Nullable Position after, @Nullable String milestoneId) {
        List<List<String>> chunks = InLists.chunks(filter.keywords(), KEYWORD_BINDINGS);
        if (chunks.size() < 2) {
            return fetchOne(filter, limit, after, milestoneId);
        }
        if (filter.match() == KeywordMatch.ANY) {
            return InLists.firstRows(chunks, chunk -> fetchOne(filter.withKeywords(chunk), limit, after, milestoneId),
                    Hit::key, TIMED_ORDER, limit);
        }
        // a row has to be in the answer of every chunk, and the first rows of one chunk need not be those of the others
        Map<Object, Hit> common = new LinkedHashMap<>();
        fetchOne(filter.withKeywords(chunks.getFirst()), Integer.MAX_VALUE, after, milestoneId)
                .forEach(hit -> common.put(hit.key(), hit));
        for (List<String> chunk : chunks.subList(1, chunks.size())) {
            common.keySet().retainAll(fetchOne(filter.withKeywords(chunk), Integer.MAX_VALUE, after, milestoneId).stream()
                    .map(Hit::key).collect(Collectors.toSet()));
        }
        return common.values().stream().sorted(TIMED_ORDER).limit(limit).toList();
    }

    private List<Hit> fetchOne(Filter filter, int limit, @Nullable Position after, @Nullable String milestoneId) {
        List<String> selects = new ArrayList<>();
        boolean hasAfter = after != null;
        if (filter.kinds().contains(Kind.ISSUE)) {
            selects.add(select(HistoryEntity.ISSUE, "status", "issue",
                    List.of("title", "symptom", "root_cause"), filter, hasAfter, milestoneId));
        }
        if (filter.kinds().contains(Kind.SPEC)) {
            selects.add(select(HistoryEntity.SPEC, "status", "spec",
                    List.of("title", "summary", "acceptance_criteria"), filter, hasAfter, milestoneId));
        }
        if (filter.kinds().contains(Kind.TASK)) {
            selects.add(select(HistoryEntity.TASK, "state", "task",
                    List.of("title", "purpose", "success_condition"), filter, hasAfter, milestoneId));
        }
        if (filter.kinds().contains(Kind.ADR)) {
            selects.add(select(HistoryEntity.ADR, "status", "adr",
                    List.of("title", "context_text", "decision_text", "alternatives", "consequences"), filter, hasAfter,
                    milestoneId));
        }
        if (filter.keywords().isEmpty()) {
            // the first rows of all are among the first rows of each table, which its index on the time gives; with a keyword
            // every row has to be looked at anyway, and a limit for each table would only keep the database from sharing the work
            selects.replaceAll(rows -> "SELECT kind, id, project_id, title, state, created_at FROM ("
                    + sqlBuilder.applyLimit(rows + " ORDER BY created_at DESC, id DESC", ":row_count") + ") first_rows");
        }
        String sql = "SELECT kind, id, project_id, title, state, created_at FROM (" + String.join(" UNION ALL ", selects)
                + ") hits ORDER BY created_at DESC, id DESC, kind DESC";
        String limitedSql = sqlBuilder.applyLimit(sql, ":row_count");
        if (ProjectScope.spansAllowed(filter.project(), filter.allowedProjects())) {
            return InLists.firstRows(ProjectScope.chunks(Objects.requireNonNull(filter.allowedProjects()), ProjectId::value,
                    Math.max(1, selects.size())),
                    chunk -> runTimed(limitedSql, filter, limit, after, milestoneId, chunk), TIMED_ORDER, limit);
        }
        return runTimed(limitedSql, filter, limit, after, milestoneId, null);
    }

    private List<Hit> runTimed(String limitedSql, Filter filter, int limit, @Nullable Position after,
            @Nullable String milestoneId, @Nullable List<String> allowedChunk) {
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
        return spec.query((rs, _) -> mapHit(rs)).list();
    }

    private static JdbcClient.StatementSpec bindCommon(JdbcClient.StatementSpec spec, Filter filter,
            @Nullable String milestoneId, @Nullable List<String> allowedChunk) {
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
        Instant createdAt = UtcTime.readPresent(rs, "created_at");
        return new Hit(kind, rs.getString("id"), rs.getString("project_id"), rs.getString("title"),
                rs.getString("state"), createdAt);
    }

    private static String select(HistoryEntity entity, String state, String table,
            List<String> textColumns, Filter filter, boolean withAfter, @Nullable String milestoneId) {
        String kind = switch (entity) {
            case ISSUE -> "'ISSUE'";
            case SPEC -> "'SPEC'";
            case TASK -> "'TASK'";
            case ADR -> "'ADR'";
            default -> throw new IllegalArgumentException("Unsupported search entity");
        };
        StringBuilder sql = new StringBuilder("SELECT ").append(kind).append(" AS kind, id, project_id, title, ")
                .append(state)
                .append(" AS state, created_at FROM ").append(table).append(" c WHERE 1 = 1");
        if (filter.project() != null) {
            sql.append(" AND project_id = :project");
        } else if (filter.allowedProjects() != null) {
            sql.append(" AND project_id IN (:allowedProjects)");
        }
        MilestoneRepository.appendItemFilter(sql, milestoneId, entity);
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
        if (filter.createdFrom() != null) {
            sql.append(" AND created_at >= :from");
        }
        if (filter.createdTo() != null) {
            sql.append(" AND created_at <= :to");
        }
        if (withAfter) {
            sql.append(" AND created_at <= :after AND (created_at < :after OR (created_at = :after AND (")
                    .append("id < :afterId OR (id = :afterId AND ").append(kind).append(" < :afterKind))))");
        }
        return sql.toString();
    }
}
