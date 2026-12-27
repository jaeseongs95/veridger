// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.value.IdOrder;

/**
 * The specifications that a test case checks ({@code test_case_spec}), read from either side. A link is written once and deleted.
 * Like every repository it joins the transaction of its caller and opens none. The case and the specification of a link are of one
 * project: the caller holds the row of the specification ({@link SpecPin}) while it links, and takes the links of a specification
 * away when it moves the specification to another project ({@link #unlinkSpec}).
 */
@Repository
@RequiredArgsConstructor
public class TestCaseSpecRepository {

    /** One link as each side sees it. */
    public record Link(String projectId, String caseId, String specId, String linkedBy, Instant linkedAt) {
    }

    private static final List<String> COLUMNS = List.of("project_id", "case_id", "spec_id", "linked_by", "linked_at");

    /** The primary key of {@code test_case_spec}, its only unique key. */
    private static final List<String> KEY = List.of("project_id", "case_id", "spec_id");

    private static final Comparator<Link> BY_CASE = Comparator.comparing(Link::caseId, IdOrder.BY_NUMBER);

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    /** Links a case to a specification; false when they are linked already (the link stays as it is). */
    public boolean link(Link link) {
        return sqlBuilder.generateInsertUnlessKey("test_case_spec", COLUMNS, KEY).insert(jdbc, statement -> statement
                .param("project_id", link.projectId()).param("case_id", link.caseId()).param("spec_id", link.specId())
                .param("linked_by", link.linkedBy()).param("linked_at", UtcTime.toDb(link.linkedAt())));
    }

    /** Takes one link away; whether there was one. */
    public boolean unlink(String project, String caseId, String specId) {
        return jdbc.sql("DELETE FROM test_case_spec WHERE project_id = :project AND case_id = :case AND spec_id = :spec")
                .param("project", project).param("case", caseId).param("spec", specId).update() == 1;
    }

    /**
     * Takes every link of a specification away, for its move to another project, and returns them in the order of their cases, so
     * that the caller records them.
     */
    public List<Link> unlinkSpec(String specId) {
        List<Link> links = casesOfSpec(specId);
        for (List<String> chunk : InLists.chunks(links.stream().map(Link::caseId).toList())) {
            jdbc.sql("DELETE FROM test_case_spec WHERE spec_id = :spec AND case_id IN (:ids)")
                    .param("spec", specId).param("ids", chunk).update();
        }
        return links;
    }

    /** The links of a specification, in the order of their cases. */
    public List<Link> casesOfSpec(String specId) {
        return jdbc.sql("SELECT project_id, case_id, spec_id, linked_by, linked_at FROM test_case_spec WHERE spec_id = :spec")
                .param("spec", specId)
                .query((rs, _) -> new Link(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        UtcTime.readPresent(rs, "linked_at")))
                .list().stream().sorted(BY_CASE).toList();
    }

    /** The links of the specifications of a project, by specification, each list in the order of the cases; one without a link has no entry. */
    public Map<String, List<Link>> casesOfSpecs(String project, Collection<String> specIds) {
        Map<String, List<Link>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(specIds)) {
            jdbc.sql("SELECT project_id, case_id, spec_id, linked_by, linked_at FROM test_case_spec WHERE spec_id IN (:ids) "
                    + "AND project_id = :project").param("ids", chunk).param("project", project)
                    .query((rs, _) -> new Link(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            UtcTime.readPresent(rs, "linked_at")))
                    .list().stream().sorted(BY_CASE)
                    .forEach(link -> out.computeIfAbsent(link.specId(), _ -> new ArrayList<>()).add(link));
        }
        return out;
    }

    /** The links of the cases of a project, by case, each list in the order of the specifications; a case without one has no entry. */
    public Map<String, List<Link>> specsOfCases(String project, Collection<String> caseIds) {
        Map<String, List<Link>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            jdbc.sql("SELECT project_id, case_id, spec_id, linked_by, linked_at FROM test_case_spec WHERE project_id = :project "
                    + "AND case_id IN (:ids) ORDER BY case_id, LENGTH(spec_id), spec_id").param("project", project).param("ids", chunk)
                    .query((rs, _) -> new Link(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            UtcTime.readPresent(rs, "linked_at")))
                    .list().forEach(link -> out.computeIfAbsent(link.caseId(), _ -> new ArrayList<>()).add(link));
        }
        return out;
    }
}
