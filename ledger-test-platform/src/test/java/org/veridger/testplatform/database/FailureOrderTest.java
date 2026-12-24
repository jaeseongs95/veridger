// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The reason of a failure in the database support is what the test sees; a cleanup that fails as well is added to it. */
@VeridgerKind("UNIT")
class FailureOrderTest {

    private static final SQLException REASON = new SQLException("the reason");
    private static final SQLException CLEANUP = new SQLException("the cleanup");

    /** What a stub answers to a method of its interface, given the name of the method. */
    private interface Answer {

        @Nullable Object to(String method) throws SQLException;
    }

    /** An object of the interface with the given answers; the methods of {@link Object} are those of the answer. */
    private static <T> T stub(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (_, method, arguments) ->
                method.getDeclaringClass() == Object.class ? method.invoke(answer, arguments) : answer.to(method.getName())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7380")
    @Test
    @DisplayName("a schema that cannot be chosen is the failure, the connection is closed, and a failure to close it is suppressed in it")
    void aFailedSchemaChoiceIsNotHidden() {
        List<String> calls = new ArrayList<>();
        DataSource pool = stub(DataSource.class, _ -> stub(Connection.class, method -> {
            calls.add(method);
            throw "close".equals(method) ? CLEANUP : REASON;
        }));

        assertThatThrownBy(() -> new SchemaDataSource(pool, "ledger").getConnection()).isSameAs(REASON)
                .satisfies(failure -> assertThat(failure.getSuppressed()).containsExactly(CLEANUP));
        assertThat(calls).containsExactly("setSchema", "close");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7381")
    @Test
    @DisplayName("a failed release of the lock is added to the failure of the work under it")
    void aFailedReleaseIsNotTheReason() {
        IllegalStateException work = new IllegalStateException("the work");

        assertThatThrownBy(() -> {
            try (Connection connection = stub(Connection.class, method -> {
                if ("close".equals(method)) {
                    return null;
                }
                throw new SQLException("no connection any more");
            }); AdvisoryLock _ = new AdvisoryLock(connection, 1)) {
                throw work;
            }
        }).isSameAs(work).satisfies(failure -> assertThat(failure.getSuppressed()).singleElement()
                .isInstanceOf(SQLException.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7382")
    @Test
    @DisplayName("a query without the row it always has fails by name instead of reading a missing row")
    void aMissingRowIsAFailure() throws SQLException {
        try (ResultSet empty = stub(ResultSet.class, _ -> false)) {
            assertThatThrownBy(() -> AdvisoryLock.requireRow(empty)).isInstanceOf(SQLException.class)
                    .hasMessageContaining("no row");
        }
    }

    /** A pool whose connections answer every statement until {@link #refusal} is set, and whose close fails when it is told to. */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class FakePool extends HikariDataSource {

        private final List<RuntimeException> refusals = new ArrayList<>();
        private @Nullable RuntimeException refusal;
        private final @Nullable RuntimeException closeFailure;
        private int closes;

        @Override
        public Connection getConnection() {
            if (refusal != null) {
                refusals.add(refusal);
                throw refusal;
            }
            return stub(Connection.class, method -> method.endsWith("Statement")
                    ? stub(PreparedStatement.class, FakePool::ofStatement) : null);
        }

        private static @Nullable Object ofStatement(String method) {
            return switch (method) {
                case "executeQuery" -> stub(ResultSet.class, FakePool::ofRow);
                case "execute" -> true;
                default -> null;
            };
        }

        private static @Nullable Object ofRow(String method) {
            return switch (method) {
                case "next" -> true;
                case "getString" -> "180000";
                default -> null;
            };
        }

        @Override
        public void close() {
            closes++;
            if (closeFailure != null) {
                throw closeFailure;
            }
        }
    }

    private static TestDatabases databasesOn(HikariDataSource admin) {
        return new TestDatabases(new DatabaseSettings("jdbc:postgresql://127.0.0.1:1/none", "owner", "app", null, null), admin);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7383")
    @Test
    @DisplayName("closing a database closes every pool and asks for the drop when pools fail; the first failure is thrown, the later ones are suppressed in it")
    void aPoolThatFailsToCloseKeepsNothingOpen() {
        IllegalStateException first = new IllegalStateException("first pool");
        IllegalArgumentException second = new IllegalArgumentException("second pool");
        IllegalArgumentException noDrop = new IllegalArgumentException("no drop");
        FakePool admin = new FakePool(null);
        ClonedDatabase database = databasesOn(admin).newEmptyDatabase();
        FakePool last = new FakePool(null);
        database.closedAtTheEnd(new FakePool(first));
        database.closedAtTheEnd(new FakePool(second));
        database.closedAtTheEnd(last);
        admin.refusal = noDrop;

        assertThatThrownBy(database::close).isSameAs(first);
        assertThat(first.getSuppressed()).containsExactly(second, noDrop);
        assertThat(last.closes).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7384")
    @Test
    @DisplayName("the end of the JVM tries to drop every copy and closes the pool, whatever kind of failure a drop ends with")
    void theEndClosesThePoolAfterFailedDrops() {
        FakePool admin = new FakePool(null);
        TestDatabases databases = databasesOn(admin);
        List<ClonedDatabase> copies = List.of(databases.newEmptyDatabase(), databases.newEmptyDatabase());
        admin.refusal = new IllegalArgumentException("no drop");

        databases.shutDown();
        databases.shutDown();

        assertThat(admin.refusals).hasSameSizeAs(copies);
        assertThat(admin.closes).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7385")
    @Test
    @DisplayName("the fixture of the sweep tries to drop each of its databases when its own pool fails to close; that failure is thrown, the others are suppressed in it")
    void theSweepFixtureDropsEverythingAfterAFailedClose() {
        IllegalStateException notClosed = new IllegalStateException("not closed");
        FakePool admin = new FakePool(null);
        IllegalArgumentException noDrop = new IllegalArgumentException("no drop");
        admin.refusal = noDrop;
        TestDatabases isolated = databasesOn(new FakePool(notClosed));
        TestDatabases databases = databasesOn(admin);

        assertThatThrownBy(() -> {
            try (var fixture = databases.new SweepFixture(isolated, "base", "old", "young", "other", "current")) {
                assertThat(fixture.isolated()).isSameAs(isolated);
            }
        }).isSameAs(notClosed);
        assertThat(notClosed.getSuppressed()).hasSize(5).containsOnly(noDrop);
    }
}
