// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneOrderBackfill.Numbered;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;

/**
 * The numbering of the milestones that the schema upgrade left with a temporary sort order (zero or below), on rows made as an
 * upgraded 14.x ledger holds them: milestones with the stored answer of the batch write that created them (exact), with history
 * rows that linked an item or created a criterion under their current name (an upper bound), with rows under an earlier name
 * only, and with no record at all.
 */
@LedgerServiceTest
class MilestoneOrderBackfillTest {

    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    private static Instant at(int hours) {
        return T0.plusSeconds(hours * 3600L);
    }

    private static void milestone(Scenario s, String project, String id, String name, long sortOrder) {
        s.ctx().jdbc().sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) "
                + "VALUES (:id, :project, :name, NULL, 'ACTIVE', :sort)")
                .param("id", id).param("project", project).param("name", name).param("sort", sortOrder).update();
    }

    private static void history(Scenario s, String project, String entity, String entityId, String op, String changes,
            Instant at) {
        // SQL, not a service: these rows are what an earlier release wrote; the counter moves past the id as the import does
        s.ctx().jdbc().sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                + "changes, reason, operation_key, project_id) VALUES (?, ?, 'claude:old', 'ledger_author', 'DECLARED', ?, "
                + "?, ?, ?, 'seeded backfill test row', ?, ?)")
                .param(s.historyIssuedNo() + 1).param(java.sql.Timestamp.from(at)).param(entity)
                .param(entityId).param(op).param(changes).param(Scenario.uuid()).param(project).update();
        s.ctx().jdbc().sql("UPDATE id_counter SET issued_no = issued_no + 1 WHERE name = 'HISTORY'").update();
    }

    private static void receipt(Scenario s, String response, Instant at) {
        s.ctx().jdbc().sql("INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, "
                + "response, created_at) VALUES (?, 'BATCH', 'aa', 'claude:old', 'ledger_author', ?, ?)")
                .param(Scenario.uuid()).param(response).param(java.sql.Timestamp.from(at)).update();
    }

    private static void criterion(Scenario s, String project, String id, String milestoneId, String code) {
        s.ctx().jdbc().sql("INSERT INTO milestone_criterion (id, id_key, project_id, code, criterion_text, state, version, "
                + "created_by, milestone_id) VALUES (:id, :id, :project, :code, 'gate', 'UNKNOWN', 1, 'claude:old', :ms)")
                .param("id", id).param("project", project).param("code", code).param("ms", milestoneId).update();
    }

    /** The sort order of each milestone of the project, by id. */
    private static Map<String, Long> orders(Scenario s, String project) {
        Map<String, Long> out = new LinkedHashMap<>();
        s.ctx().jdbc().sql("SELECT id, sort_order FROM milestone WHERE project_id = :p ORDER BY sort_order")
                .param("p", project).query(rs -> {
                    out.put(rs.getString("id"), rs.getLong("sort_order"));
                });
        return out;
    }

    @Test
    @DisplayName("MSO-04: the milestones without a record come first by their name as a person reads it, then the others by the earliest record: the answer of the batch write that created one wins over an earlier link under the same name, a link or a criterion creation under an earlier name is not matched, and a 15.0.0 creation row is exact")
    void theMilestonesAreNumberedByTheRecordsOfTheirCreation(Scenario s) {
        String project = s.projectId();
        String tag = Scenario.uuid().substring(0, 8);
        String created = "e1-" + tag;
        String linked = "e2-" + tag;
        String gated = "e3-" + tag;
        String madeIn15 = "h-" + tag;
        milestone(s, project, "a-" + tag, "1.0.10", -1);
        milestone(s, project, "b-" + tag, "1.0.9", -2);
        milestone(s, project, "r-" + tag, "renamed", -3);
        milestone(s, project, created, "rc", -4);
        milestone(s, project, linked, "linked", -5);
        milestone(s, project, gated, "gated", -6);
        milestone(s, project, madeIn15, "hist", -7);
        // a link under the name the milestone had before it was renamed is not matched
        history(s, project, "ISSUE", "X-I-1", "LINK", "{\"milestone\":[null,\"old name\"]}", at(0));
        // the answer of the batch write (inside the results of a whole batch) is exact; the earlier link under the same name
        // (a name used before by another milestone) is not taken
        receipt(s, "{\"status\":\"COMMITTED\",\"results\":[{\"project_id\":\"" + project + "\",\"milestone_id\":\""
                + created + "\",\"name\":\"rc\",\"created\":true}]}", at(3));
        history(s, project, "ISSUE", "X-I-2", "CREATE", "{\"title\":[null,\"t\"],\"milestone\":[null,\"rc\"]}", at(1));
        // an answer that did not create the milestone (a link) gives no time; the link row is the upper bound
        receipt(s, "{\"project_id\":\"" + project + "\",\"milestone_id\":\"" + linked + "\",\"created\":false}", at(0));
        history(s, project, "TASK", "X-T-1", "LINK", "{\"milestone\":[null,\"linked\"]}", at(2));
        // a criterion created under the current name is an upper bound; one created under another name is not matched
        criterion(s, project, "X-C-1-" + tag, gated, "G-1");
        criterion(s, project, "X-C-2-" + tag, gated, "G-2");
        history(s, project, "CRITERION", "X-C-1-" + tag, "CREATE", "{\"milestone\":[null,\"gated\"]}", at(4));
        history(s, project, "CRITERION", "X-C-2-" + tag, "CREATE", "{\"milestone\":[null,\"previous\"]}", at(0));
        history(s, project, "MILESTONE", madeIn15, "CREATE", "{\"name\":[null,\"hist\"]}", at(5));

        List<Numbered> numbered = s.bean(MilestoneOrderBackfill.class).backfill();

        assertThat(numbered).filteredOn(n -> n.projectId().equals(project)).containsExactly(new Numbered(project, 7, 4, 3));
        assertThat(orders(s, project)).containsExactly(Map.entry("b-" + tag, 1L), Map.entry("a-" + tag, 2L),
                Map.entry("r-" + tag, 3L), Map.entry(linked, 4L), Map.entry(created, 5L), Map.entry(gated, 6L),
                Map.entry(madeIn15, 7L));
    }

    @Test
    @DisplayName("MSO-05: a run that stops part way leaves the projects it numbered numbered and the others as they were; the next run numbers only those, and a run after it changes nothing")
    void aRunThatStoppedIsCompletedByTheNextAndASecondRunChangesNothing(Scenario s) {
        List<String> projects = Stream.of(s.otherProject(), s.otherProject()).sorted().toList();
        String first = projects.get(0);
        String second = projects.get(1);
        // milestone ids are unique across projects
        String m1 = first + "-m1";
        String m2 = first + "-m2";
        String n1 = second + "-m1";
        String n2 = second + "-m2";
        String n3 = second + "-m3";
        milestone(s, first, m1, "b", -1);
        milestone(s, first, m2, "a", 0);
        milestone(s, second, n1, "z", -1);
        milestone(s, second, n2, "y", -2);
        milestone(s, second, n3, "x", 5);
        MilestoneOrderBackfill stopping = stoppingAt(s, second);

        assertThat(catchThrowable(stopping::backfill)).hasMessage("stopped at the second project");
        assertThat(orders(s, first)).containsExactly(Map.entry(m2, 1L), Map.entry(m1, 2L));
        assertThat(orders(s, second)).containsExactly(Map.entry(n2, -2L), Map.entry(n1, -1L), Map.entry(n3, 5L));

        MilestoneOrderBackfill backfill = s.bean(MilestoneOrderBackfill.class);
        List<Numbered> next = backfill.backfill();
        assertThat(next).extracting(Numbered::projectId).contains(second).doesNotContain(first);
        // a project with one milestone numbered already is numbered as a whole: x, y, z by their names
        assertThat(orders(s, second)).containsExactly(Map.entry(n3, 1L), Map.entry(n2, 2L), Map.entry(n1, 3L));

        assertThat(backfill.backfill()).extracting(Numbered::projectId).doesNotContain(first, second);
        assertThat(orders(s, first)).containsExactly(Map.entry(m2, 1L), Map.entry(m1, 2L));
        assertThat(orders(s, second)).containsExactly(Map.entry(n3, 1L), Map.entry(n2, 2L), Map.entry(n1, 3L));
    }

    /**
     * A backfill whose projects are numbered by the transactional service, except {@code stopAt}: numbering it fails as a
     * database failure would.
     */
    private static MilestoneOrderBackfill stoppingAt(Scenario s, String stopAt) {
        MilestoneOrderNumbering real = s.bean(MilestoneOrderNumbering.class);
        MilestoneOrderNumbering failing = new MilestoneOrderNumbering(null, null, null, null) {
            @Override
            public List<String> projectsToNumber() {
                return real.projectsToNumber();
            }

            @Override
            public Map<String, Instant> createdByReceipts() {
                return real.createdByReceipts();
            }

            @Override
            public Numbered number(String project, Map<String, Instant> createdByReceipts) {
                if (project.equals(stopAt)) {
                    throw new IllegalStateException("stopped at the second project");
                }
                return Objects.requireNonNull(real.number(project, createdByReceipts));
            }
        };
        return new MilestoneOrderBackfill(failing);
    }
}
