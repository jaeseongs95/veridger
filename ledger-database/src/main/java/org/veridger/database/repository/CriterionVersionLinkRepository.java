// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.AuthorId;
import tools.jackson.databind.json.JsonMapper;

/**
 * Settles, by the decision of the operator, the release criteria of a 12.x database that are linked to a project version other
 * than their own milestone, before {@code V32__unify_milestones.sql}. The milestone model has no place for such a link (a criterion
 * belongs to one milestone, a milestone link holds issues, specs and tasks), so V32 would drop it with its table; without a
 * decision its data check stops the run ({@link MigrationDataCheckRepository}, {@code project_version_item.not_carried}).
 *
 * <ul>
 * <li>{@link Decision#DISCARD}: every such link gets one history row of its criterion, {@code UNLINK}, that names the version id
 *     and name it had, and the link is removed.
 * <li>{@link Decision#KEEP}: every such link gets one history row of its criterion, {@code LINK}, that names the version id and
 *     name with {@code criterion_version_link = keep}, so that a later release can restore it; the link itself goes as V32 drops
 *     its table (it is removed right after its row, so that the check does not count it).
 * </ul>
 *
 * <p>A link of this kind names a criterion and a version id (with a name) of its own project that exist, and the criterion's
 * milestone is no name of that id in the project. A 12.x version id could have several names in one project, and a link to it
 * stood for each of them (as V32 reads it), so such a link gets one row per name. A criterion link that names no such criterion
 * or version is not one; it stays for the checks. The rows are written as the owner ({@code user:owner}) through the admin
 * channel, like the other writes of the owner that are not state changes, with one operation key for the run, at the time of the
 * attempt.
 *
 * <p>It runs inside the attempt of V32, after the lock of its tables and before the repair of the version ids
 * ({@link ProjectVersionIdRepair}) and the data checks: it reads the links as 12.x stored them, with the version ids they name
 * (the repair gives some versions a new id and leaves a criterion link of no name of its criterion's milestone where it is).
 * A refusal of a check undoes the rows and the removals with the attempt. History rows are only inserted. Only plain ANSI
 * statements on the tables of V31.
 */
@Repository
public class CriterionVersionLinkRepository {

    private static final Logger LOG = LoggerFactory.getLogger(CriterionVersionLinkRepository.class);

    /** The schema file that the decision is for. */
    public static final String FILE = "V32__unify_milestones.sql";

    /** The reason of a row of {@link Decision#DISCARD}. */
    public static final String DISCARD_REASON =
            "Release criterion link to another version removed by the operator's decision during the upgrade to milestones";
    /** The reason of a row of {@link Decision#KEEP}. */
    public static final String KEEP_REASON =
            "Release criterion link to another version kept on record by the operator's decision during the upgrade to milestones";

    /** What the operator decided for the links of release criteria to another version. */
    public enum Decision {
        /** No decision: the data check of V32 counts the links and stops the run. */
        NONE,
        /** Remove the links and record each removal. */
        DISCARD,
        /** Record each link for a later restore; V32 drops the link itself. */
        KEEP
    }

    /** One link and one name of the version it names: the project, the criterion, the version id and the version name. */
    public record Link(String projectId, String criterionId, String versionId, String versionName) {
    }

    private static final String LINKS = """
            SELECT DISTINCT pvi.project_id, pvi.item_id, pvi.version_id, pv.name FROM project_version_item pvi
            JOIN project_version pv ON pv.project_id = pvi.project_id AND pv.id = pvi.version_id
            WHERE pvi.item_kind = 'criterion' AND pvi.item_id IS NOT NULL AND pv.name IS NOT NULL
              AND EXISTS (SELECT 1 FROM project p WHERE p.id = pvi.project_id)
              AND EXISTS (SELECT 1 FROM milestone_criterion c WHERE c.project_id = pvi.project_id AND c.id = pvi.item_id)
              AND NOT EXISTS (
                SELECT 1 FROM project_version k
                JOIN milestone_criterion m ON m.project_id = k.project_id AND m.milestone_name = k.name
                WHERE k.project_id = pvi.project_id AND k.id = pvi.version_id AND m.id = pvi.item_id
              )
            ORDER BY pvi.project_id, pvi.item_id, pvi.version_id, pv.name
            """;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;
    private final IdAllocator ids;

    public CriterionVersionLinkRepository(JdbcClient jdbc, IdAllocator ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    /**
     * Settles the links before the schema file of this name (only V32) as decided, at the time {@code at}, and returns them in
     * order; nothing for another file or {@link Decision#NONE}.
     */
    public List<Link> settleBefore(String fileName, Decision decision, Instant at) {
        if (!FILE.equals(fileName) || decision == Decision.NONE) {
            return List.of();
        }
        List<Link> links = jdbc.sql(LINKS)
                .query((rs, row) -> new Link(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
        if (links.isEmpty()) {
            return links;
        }
        boolean discard = decision == Decision.DISCARD;
        String operationKey = UUID.randomUUID().toString();
        long first = ids.reserveRange(Counter.HISTORY, links.size());
        for (int i = 0; i < links.size(); i++) {
            Link link = links.get(i);
            record(first + i, at, link, discard, operationKey);
            // a link to an id of several names is one row of the table: the first of its names removes it
            jdbc.sql("""
                    DELETE FROM project_version_item
                    WHERE project_id = :p AND version_id = :v AND item_kind = 'criterion' AND item_id = :c
                    """).param("p", link.projectId()).param("v", link.versionId()).param("c", link.criterionId()).update();
            LOG.warn("V32: project {} criterion {} link to version \"{}\" ({}) {} by the decision of the operator",
                    link.projectId(), link.criterionId(), link.versionName(), link.versionId(),
                    discard ? "removed" : "kept on record");
        }
        return List.copyOf(links);
    }

    private void record(long id, Instant at, Link link, boolean discard, String operationKey) {
        jdbc.sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes,
                                     reason, operation_key, project_id)
                VALUES (:id, :at, :author, :login, :assurance, :entity, :criterion, :op, :changes, :reason, :key, :project)
                """)
                .param("id", id)
                .param("at", UtcTime.toDb(at))
                .param("author", AuthorId.OWNER.value())
                .param("login", Channel.ADMIN.login())
                .param("assurance", ActorAssurance.DECLARED.name())
                .param("entity", HistoryEntity.CRITERION.name())
                .param("criterion", link.criterionId())
                .param("op", (discard ? HistoryOp.UNLINK : HistoryOp.LINK).name())
                .param("changes", changes(link, discard))
                .param("reason", discard ? DISCARD_REASON : KEEP_REASON)
                .param("key", operationKey)
                .param("project", link.projectId())
                .update();
    }

    /**
     * The changes of the row, in the form of the history ({@code field: [before, after]}): the version name under
     * {@code project_version}, the field a 12.x link of a criterion to a version was recorded with, its id, and the decision.
     */
    static String changes(Link link, boolean discard) {
        Map<String, List<String>> changes = new LinkedHashMap<>();
        changes.put("project_version", pair(discard, link.versionName()));
        changes.put("project_version_id", pair(discard, link.versionId()));
        changes.put("criterion_version_link", pair(false, discard ? "discard" : "keep"));
        return JSON.writeValueAsString(changes);
    }

    /** {@code [value, null]} for what was removed, {@code [null, value]} for what is there. */
    private static List<String> pair(boolean removed, String value) {
        List<String> pair = new ArrayList<>(2);
        pair.add(removed ? value : null);
        pair.add(removed ? null : value);
        return pair;
    }
}
