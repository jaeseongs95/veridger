// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.KeywordMatch;
import org.veridger.database.repository.SearchQueryRepository;
import org.veridger.database.repository.SearchQueryRepository.Filter;
import org.veridger.database.repository.SearchQueryRepository.Hit;
import org.veridger.database.repository.SearchQueryRepository.Kind;
import org.veridger.database.repository.SearchQueryRepository.Position;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** REPO-060 (F7): the names of the SQL parameters of the search never come from a value; and the pages of a search over several kinds. */
@VeridgerKind("INT")
@LedgerDataJdbcTest
@RequiredArgsConstructor
class SearchQueryRepositoryJdbcTest {

    private final JdbcClient jdbc;

    private final SearchQueryRepository search;

    private void issue(String id, String status) {
        jdbc.sql("INSERT INTO issue (id, project_id, title, category, severity, status, symptom, root_cause, version, "
                + "created_at, updated_at, created_by) VALUES (:id, 'P1', :id, 'c', 'P2', :status, 'b', 'r', 1, "
                + "TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00', 'user:owner')")
                .param("id", id).param("status", status).update();
    }

    private List<String> found(Set<String> excludedStatuses) {
        Filter filter = new Filter(ProjectId.of("P1"), Set.of(Kind.ISSUE), List.of(), KeywordMatch.ANY,
                excludedStatuses, null, null);
        return search.page(filter, MaxRows.DEFAULT, null).rows().stream().map(Hit::id).sorted().toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0490")
    @Test
    @DisplayName("REPO-060 excluded statuses are bind values named by position: a status that looks like SQL excludes nothing and breaks nothing")
    void anExcludedStatusNeverBecomesPartOfTheStatement() {
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('P1', 'P1', 'p', 1, 'user:owner')")
                .update();
        issue("P1-I-0001", "OPEN");
        issue("P1-I-0002", "RESOLVED");
        issue("P1-I-0003", "VERIFIED");

        assertThat(found(Set.of())).containsExactly("P1-I-0001", "P1-I-0002", "P1-I-0003");
        assertThat(found(Set.of("OPEN"))).containsExactly("P1-I-0002", "P1-I-0003");
        assertThat(found(Set.of("OPEN", "RESOLVED"))).containsExactly("P1-I-0003");
        // a value that is text of SQL, spaces and quotes: it is only a value that no status equals
        assertThat(found(Set.of("OPEN", "X') OR 1 = 1 --", "a b", "x'y"))).containsExactly("P1-I-0002", "P1-I-0003");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM issue").query(Long.class).single()).isEqualTo(3L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0491")
    @Test
    @DisplayName("a page that ends inside one kind goes on with the rest of it and the other kinds, in the order of their time")
    void aPageGoesOnAcrossTheKinds() {
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('P1', 'P1', 'p', 1, 'user:owner')")
                .update();
        jdbc.sql("INSERT INTO issue (id, project_id, title, category, severity, status, symptom, root_cause, version, "
                + "created_at, updated_at, created_by) VALUES "
                + "('P1-I-0001', 'P1', 'alpha 1', 'c', 'P2', 'OPEN', 'b', 'r', 1, TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00', 'user:owner'), "
                + "('P1-I-0002', 'P1', 'alpha 2', 'c', 'P2', 'OPEN', 'b', 'r', 1, TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00', 'user:owner')")
                .update();
        jdbc.sql("INSERT INTO spec (id, id_key, project_id, title, status, version, created_at, updated_at, created_by) "
                + "VALUES ('P1-S-1', 'P1-S-1', 'P1', 'alpha spec', 'DRAFT', 1, TIMESTAMP '2026-11-05 09:00:00', TIMESTAMP '2026-11-05 09:00:00', 'user:owner')")
                .update();
        jdbc.sql("INSERT INTO task (id, id_key, project_id, title, state, version, created_at, updated_at, created_by) "
                + "VALUES ('P1-T-1', 'P1-T-1', 'P1', 'alpha task', 'PLANNED', 1, TIMESTAMP '2026-11-05 08:00:00', TIMESTAMP '2026-11-05 08:00:00', 'user:owner')")
                .update();

        Filter allKinds = new Filter(ProjectId.of("P1"), Set.of(Kind.values()), List.of("alpha"), KeywordMatch.ALL,
                Set.of(), null, null);
        // Page 1 (size 2): the two issues (P1-I-0002, P1-I-0001)
        KeysetPage<Hit> p1 = search.page(allKinds, new MaxRows(2), null);
        assertThat(p1.truncated()).isTrue();
        assertThat(p1.rows()).extracting(Hit::id).containsExactly("P1-I-0002", "P1-I-0001");

        // Page 2 (size 2): the specification and the task, which are older
        Hit last = p1.rows().getLast();
        KeysetPage<Hit> p2 = search.page(allKinds, new MaxRows(2), new Position(last.createdAt(), last.kind(), last.id()));
        assertThat(p2.truncated()).isFalse();
        assertThat(p2.rows()).extracting(Hit::id).containsExactly("P1-S-1", "P1-T-1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10352")
    @Test
    @DisplayName("a search without a keyword over all projects, read page by page, gives every record of every kind once, the newest first, also "
            + "where many have the same time")
    void aSearchWithoutAKeywordGivesEveryRecordOnce() {
        for (String project : List.of("P1", "P2")) {
            jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES (:id, :id, 'p', 1, 'user:owner')")
                    .param("id", project).update();
        }
        for (int number = 1; number <= 5; number++) {
            for (String project : List.of("P1", "P2")) {
                Map<String, Object> row = Map.of("id", project + "-%s-" + number, "project", project,
                        "at", LocalDateTime.of(2026, 11, 5 + number / 3, 10, 0));
                insert("issue (id, project_id, title, category, severity, status, symptom, root_cause, version, created_at, "
                        + "updated_at, created_by) VALUES (:id, :project, 't', 'c', 'P2', 'OPEN', 'b', 'r', 1, :at, :at, 'user:owner')",
                        row, "I");
                insert("spec (id, id_key, project_id, title, status, version, created_at, updated_at, created_by) "
                        + "VALUES (:id, :id, :project, 't', 'DRAFT', 1, :at, :at, 'user:owner')", row, "S");
                insert("task (id, id_key, project_id, title, state, version, created_at, updated_at, created_by) "
                        + "VALUES (:id, :id, :project, 't', 'PLANNED', 1, :at, :at, 'user:owner')", row, "T");
            }
        }
        Filter everything = new Filter(null, Set.of(Kind.values()), List.of(), KeywordMatch.ANY, Set.of(), null, null);

        List<Hit> walked = new ArrayList<>();
        Position after = null;
        KeysetPage<Hit> page;
        do {
            page = search.page(everything, new MaxRows(4), after);
            walked.addAll(page.rows());
            after = new Position(walked.getLast().createdAt(), walked.getLast().kind(), walked.getLast().id());
        } while (page.truncated());

        assertThat(walked).hasSize(30).doesNotHaveDuplicates().isSortedAccordingTo(
                Comparator.comparing(Hit::createdAt).thenComparing(Hit::id).reversed());
        assertThat(search.page(everything, MaxRows.DEFAULT, null).rows()).isEqualTo(walked);
    }

    private void insert(String rest, Map<String, Object> row, String kind) {
        jdbc.sql("INSERT INTO " + rest).params(row).param("id", String.valueOf(row.get("id")).formatted(kind)).update();
    }
}
