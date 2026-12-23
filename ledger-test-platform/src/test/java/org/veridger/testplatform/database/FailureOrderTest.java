// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

    @Test
    @DisplayName("a query without the row it always has fails by name instead of reading a missing row")
    void aMissingRowIsAFailure() throws SQLException {
        try (ResultSet empty = stub(ResultSet.class, _ -> false)) {
            assertThatThrownBy(() -> AdvisoryLock.requireRow(empty)).isInstanceOf(SQLException.class)
                    .hasMessageContaining("no row");
        }
    }
}
