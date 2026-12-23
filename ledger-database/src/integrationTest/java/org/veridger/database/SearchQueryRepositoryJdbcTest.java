// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.KeywordMatch;
import org.veridger.database.repository.SearchQueryRepository;
import org.veridger.database.repository.SearchQueryRepository.Filter;
import org.veridger.database.repository.SearchQueryRepository.Hit;
import org.veridger.database.repository.SearchQueryRepository.Kind;
import org.veridger.database.repository.SearchQueryRepository.Position;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.schema.LedgerSchemaConfiguration;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.domain.value.MaxRows;
import org.veridger.testplatform.database.ClonedDataSourceConfiguration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.veridger.domain.value.ProjectId;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * REPO-060 (F7), as a {@code @JdbcTest} slice (principle 7.2: a repository is tested with the JDBC slice, on the PostgreSQL
 * of the test PC, with no other bean than the repository and the schema): the names of the SQL parameters of the
 * search never come from a value. The schema (named by {@code ledger.schema.name}, one of its own) is built by the real
 * {@code db/V*.sql} files when the context starts; every test runs in a transaction that Spring rolls back.
 */
// The DataSource is the one of the test database support (the shared pool, every connection in the schema of this context), so
// Boot's own replacement of the database is switched off (Replace.NONE).
@VeridgerKind("INT")
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = SearchQueryRepositoryJdbcTest.Slice.class, initializers = ClonedDatabaseInitializer.class)
class SearchQueryRepositoryJdbcTest {

    /** The slice: the schema services, the repository under test, the clock and the client they need. */
    @Configuration(proxyBeanMethods = false)
    @Import({LedgerSchemaConfiguration.class, SearchQueryRepository.class, SqlBuilder.class,
            ClonedDataSourceConfiguration.class})
    static class Slice {

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        JdbcClient jdbcClient(DataSource dataSource) {
            return JdbcClient.create(dataSource);
        }

        /** Builds the schema once, when the context starts (DDL is not part of the rolled back test transaction). */
        @Bean
        SmartInitializingSingleton schemaIsMigrated(SchemaMigrator migrator) {
            return migrator::migrate;
        }
    }

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private SearchQueryRepository search;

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
    @DisplayName("split multi-kind pagination walks timestamped kinds before criteria and resumes criteria at Instant.EPOCH")
    void splitMultiKindPaginationAcrossTimestampedAndCriteria() {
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
        jdbc.sql("INSERT INTO milestone (id, project_id, name, status, sort_order) VALUES ('ms-m1', 'P1', 'm1', 'ACTIVE', 1)")
                .update();
        jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, criterion_text, state, version, created_by) VALUES "
                + "('P1-C-1', 'P1-C-1', 'P1', 'ms-m1', 'C1', 'alpha c1', 'UNKNOWN', 1, 'user:owner'), "
                + "('P1-C-2', 'P1-C-2', 'P1', 'ms-m1', 'C2', 'alpha c2', 'UNKNOWN', 1, 'user:owner')")
                .update();

        Filter allKinds = new Filter(ProjectId.of("P1"), Set.of(Kind.values()), List.of("alpha"), KeywordMatch.ALL,
                Set.of(), null, null);
        // Page 1 (size 2): full from timestamped rows (P1-I-0002, P1-I-0001)
        KeysetPage<Hit> p1 = search.page(allKinds, new MaxRows(2), null);
        assertThat(p1.truncated()).isTrue();
        assertThat(p1.rows()).extracting(Hit::id).containsExactly("P1-I-0002", "P1-I-0001");

        // Page 2 (size 3): remaining 2 timestamped (P1-S-1, P1-T-1) + first criterion (P1-C-2)
        Hit last1 = p1.rows().getLast();
        KeysetPage<Hit> p2 = search.page(allKinds, new MaxRows(3),
                new Position(Objects.requireNonNull(last1.createdAt(), "last1.createdAt"), last1.kind(), last1.id()));
        assertThat(p2.truncated()).isTrue();
        assertThat(p2.rows()).extracting(Hit::id).containsExactly("P1-S-1", "P1-T-1", "P1-C-2");
        assertThat(p2.rows().getLast().createdAt()).isNull();

        // Page 3 (size 3): cursor at Instant.EPOCH skips timestamped tables and seeks milestone_criterion
        Hit last2 = p2.rows().getLast();
        KeysetPage<Hit> p3 = search.page(allKinds, new MaxRows(3),
                new Position(Instant.EPOCH, last2.kind(), last2.id()));
        assertThat(p3.truncated()).isFalse();
        assertThat(p3.rows()).extracting(Hit::id).containsExactly("P1-C-1");

        // Criterion-only with time bound returns empty
        Filter critTimed = new Filter(ProjectId.of("P1"), Set.of(Kind.CRITERION), List.of("alpha"), KeywordMatch.ANY,
                Set.of(), Instant.parse("2026-11-01T00:00:00Z"), null);
        assertThat(search.page(critTimed, MaxRows.DEFAULT, null).rows()).isEmpty();
    }
}
