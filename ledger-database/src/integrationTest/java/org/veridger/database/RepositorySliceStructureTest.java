// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.LedgerDataJdbcTest;

/**
 * the round trip of every aggregate ({@code AggregateRepositoryTest}) and the query repositories
 * ({@code QueryRepositoryTest}) run as {@code @DataJdbcTest} slices on the test PostgreSQL (a schema of its own built by the
 * migrator, every test in a transaction that is rolled back); the tests that are not moved keep their own form, for the reasons
 * that the catalogue names: a committed row that another connection must see, concurrent callers, a statement that fails on
 * purpose, the pool of another account or zone, the DDL itself.
 */
@VeridgerKind("INT")
class RepositorySliceStructureTest {

    private static final List<String> MOVED = List.of("org.veridger.database.AggregateRepositoryTest",
            "org.veridger.database.QueryRepositoryTest");

    /** Not moved: a committed row that another connection must see, or concurrent callers. */
    private static final List<String> COMMITTED_OR_CONCURRENT = List.of("org.veridger.database.CounterTest",
            "org.veridger.database.CaseSequenceTest", "org.veridger.database.ReadQueryRepositoryTest",
            "org.veridger.database.ReceiptAndJsonTest", "org.veridger.database.GrantStateTest",
            "org.veridger.database.SessionKeyStateTest");

    /** Not moved: a statement that fails on purpose ends the transaction of the test in PostgreSQL. */
    private static final List<String> FAILS_ON_PURPOSE = List.of("org.veridger.database.ConstraintTest");

    /** Not moved: the pool of another account or zone. */
    private static final List<String> OTHER_POOL = List.of("org.veridger.database.DmlAccountTest",
            "org.veridger.database.ApplicationAccountAccessTest", "org.veridger.database.TimeZoneTest");

    /** Not moved: the DDL itself. */
    private static final List<String> SCHEMA_TESTS = List.of("org.veridger.database.SchemaMigratorTest",
            "org.veridger.database.SchemaCatalogTest");

    private static Class<?> load(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new AssertionError("the class " + name + " is named by the catalogue and does not exist", e);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0247")
    @Test
    @DisplayName("AggregateRepositoryTest and QueryRepositoryTest are @DataJdbcTest slices of the ledger (the test schema of the migrator), and each of their tests runs in a transaction that is rolled back")
    void w7Slice01_theRepositoryTestsAreSlices() {
        for (String name : MOVED) {
            Class<?> type = load(name);
            assertThat(AnnotatedElementUtils.hasAnnotation(type, LedgerDataJdbcTest.class)).as(name).isTrue();
            assertThat(AnnotatedElementUtils.hasAnnotation(type, Transactional.class))
                    .as("%s runs every test in a transaction that is rolled back", name).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0248")
    @Test
    @DisplayName("the tests that need a committed row, concurrent callers, a failing statement, the pool of another account or zone, or the DDL itself keep their form and are not slices")
    void w7Slice01_theOtherTestsKeepTheirForm() {
        List<String> notMoved = new java.util.ArrayList<>();
        notMoved.addAll(COMMITTED_OR_CONCURRENT);
        notMoved.addAll(FAILS_ON_PURPOSE);
        notMoved.addAll(OTHER_POOL);
        notMoved.addAll(SCHEMA_TESTS);
        for (String name : notMoved) {
            assertThat(AnnotatedElementUtils.hasAnnotation(load(name), LedgerDataJdbcTest.class))
                    .as("%s keeps its own form", name).isFalse();
        }
    }
}
