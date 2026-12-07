// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.value.Sha256;

/**
 * Gives every project version of a 12.x database an id of its own before {@code V32__unify_milestones.sql} folds the versions into
 * milestones. A milestone id is unique in the whole ledger, a version id of 12.x was not: the table had no key, so one id could
 * stand for versions of two projects, or for two names in one project. V32 keeps one version per id, so each of the others would
 * not become a milestone and its links would not be carried.
 *
 * <p>The repair is deterministic and runs inside the attempt of V32, after the lock of its tables and before its data checks, so
 * it is undone with the attempt when a check refuses the file. Per version id, the version that V32 keeps as it is stays as it is:
 * the lowest project, and in it the lowest name. Every other (project, id, name) gets the id {@link #candidateId}: a hash of the
 * three, with the lowest attempt number that no version has yet. Its links move with it: the links of issues, specs and tasks of
 * the old id in its project are copied to the new id (a link named the id, and every name of the id in that project is that
 * version); a link of a release criterion moves to the version whose name is the milestone of the criterion, where V32 takes it
 * as the membership of the criterion. A copied link is removed from the old id when no version of the project has that id
 * any more. A criterion link that names a version with no name of the criterion's milestone stays where it is, for the data
 * checks to count.
 *
 * <p>Every new id is logged with the project, the name and the old id. Only plain ANSI statements on the tables of V31.
 */
@Repository
public class ProjectVersionIdRepair {

    private static final Logger LOG = LoggerFactory.getLogger(ProjectVersionIdRepair.class);

    /** The schema file that the repair prepares. */
    public static final String FILE = "V32__unify_milestones.sql";

    /** One new id: the project, the name of the version, the id it had and the id it has. */
    public record Rekeyed(String projectId, String name, String oldId, String newId) {
    }

    private record Version(String projectId, String id, String name) {
    }

    private record Link(String projectId, String versionId) {
    }

    /** The versions that V32 would not keep under their id: another project or another name holds it. */
    private static final String SHARED_IDS = """
            SELECT DISTINCT pv.project_id, pv.id, pv.name FROM project_version pv
            WHERE pv.id IS NOT NULL AND pv.name IS NOT NULL
              AND EXISTS (SELECT 1 FROM project p WHERE p.id = pv.project_id)
              AND (pv.project_id <> (
                     SELECT MIN(k.project_id) FROM project_version k
                     WHERE k.id = pv.id AND k.name IS NOT NULL
                       AND EXISTS (SELECT 1 FROM project p2 WHERE p2.id = k.project_id))
                   OR pv.name <> (
                     SELECT MIN(n.name) FROM project_version n
                     WHERE n.id = pv.id AND n.project_id = pv.project_id AND n.name IS NOT NULL))
            ORDER BY pv.project_id, pv.id, pv.name
            """;

    private final JdbcClient jdbc;

    public ProjectVersionIdRepair(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Repairs the version ids before the schema file of this name (only V32) and returns the new ids, in order. */
    public List<Rekeyed> repairBefore(String fileName) {
        if (!FILE.equals(fileName)) {
            return List.of();
        }
        List<Version> shared = jdbc.sql(SHARED_IDS)
                .query((rs, row) -> new Version(rs.getString(1), rs.getString(2), rs.getString(3))).list();
        Set<Link> left = new LinkedHashSet<>();
        List<Rekeyed> rekeyed = new ArrayList<>();
        for (Version version : shared) {
            String newId = freeId(version);
            rekey(version, newId);
            left.add(new Link(version.projectId(), version.id()));
            rekeyed.add(new Rekeyed(version.projectId(), version.name(), version.id(), newId));
            LOG.warn("V32: project {} version \"{}\" gets the id {} in place of {}, which another version holds",
                    version.projectId(), version.name(), newId, version.id());
        }
        for (Link link : left) {
            jdbc.sql("""
                    DELETE FROM project_version_item
                    WHERE project_id = :p AND version_id = :old AND (item_kind IS NULL OR item_kind <> 'criterion')
                      AND NOT EXISTS (SELECT 1 FROM project_version pv WHERE pv.project_id = :p AND pv.id = :old)
                    """).param("p", link.projectId()).param("old", link.versionId()).update();
        }
        return List.copyOf(rekeyed);
    }

    private void rekey(Version version, String newId) {
        jdbc.sql("""
                INSERT INTO project_version_item (project_id, version_id, item_kind, item_id)
                SELECT DISTINCT pvi.project_id, :new, pvi.item_kind, pvi.item_id FROM project_version_item pvi
                WHERE pvi.project_id = :p AND pvi.version_id = :old
                  AND (pvi.item_kind IS NULL OR pvi.item_kind <> 'criterion')
                """).param("new", newId).param("p", version.projectId()).param("old", version.id()).update();
        jdbc.sql("""
                UPDATE project_version_item SET version_id = :new
                WHERE project_id = :p AND version_id = :old AND item_kind = 'criterion'
                  AND EXISTS (
                    SELECT 1 FROM milestone_criterion c
                    WHERE c.project_id = :p AND c.id = project_version_item.item_id AND c.milestone_name = :name
                  )
                """).param("new", newId).param("p", version.projectId()).param("old", version.id())
                .param("name", version.name()).update();
        jdbc.sql("UPDATE project_version SET id = :new WHERE project_id = :p AND id = :old AND name = :name")
                .param("new", newId).param("p", version.projectId()).param("old", version.id())
                .param("name", version.name()).update();
    }

    /** The first candidate id of the version that no version has (an id given before in this run is in the table already). */
    private String freeId(Version version) {
        for (int attempt = 0;; attempt++) {
            String candidate = candidateId(version.projectId(), version.id(), version.name(), attempt);
            if (jdbc.sql("SELECT COUNT(*) FROM project_version WHERE id = :id")
                    .param("id", candidate).query(Long.class).single() == 0) {
                return candidate;
            }
        }
    }

    /**
     * The new id of a version, for one attempt: the first 16 bytes of the SHA-256 of {@code V32}, the project, the old id, the name
     * and the attempt (separated by a zero character), written as 32 hexadecimal digits in the groups 8-4-4-4-12, 36 characters as
     * the id column of 12.x holds.
     */
    public static String candidateId(String projectId, String oldId, String name, int attempt) {
        String seed = String.join("\u0000", "V32", projectId, oldId, name, Integer.toString(attempt));
        String hex = Sha256.ofText(seed).hex();
        return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-"
                + hex.substring(20, 32);
    }
}
