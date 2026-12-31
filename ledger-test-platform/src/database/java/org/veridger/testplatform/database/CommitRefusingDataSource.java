// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * A DataSource whose connections do everything the real ones do except commit: a commit is refused with an {@link SQLException}
 * (the way a database refuses a transaction at its end: a serialization failure, a deferred constraint, a lost connection) and
 * the transaction is rolled back, as the database ends it. The statements before it run. For the test of what a command leaves
 * behind when the end of its transaction fails.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CommitRefusingDataSource {

    /** The message of the refusal. */
    public static final String REFUSAL = "the commit is refused (test)";

    public static DataSource around(DataSource target) {
        return (DataSource) Proxy.newProxyInstance(CommitRefusingDataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class}, (_, method, arguments) -> {
                    Object result = call(target, method, arguments);
                    return result instanceof Connection connection ? refusingCommit(connection) : result;
                });
    }

    private static Connection refusingCommit(Connection connection) {
        return (Connection) Proxy.newProxyInstance(CommitRefusingDataSource.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (_, method, arguments) -> {
                    if ("commit".equals(method.getName())) {
                        // a database that refuses a commit has ended the transaction (the work is gone); Spring does not roll
                        // back after a failed commit by default, and leaving the work pending would let the reset of the
                        // auto-commit mode commit it
                        connection.rollback();
                        throw new SQLException(REFUSAL);
                    }
                    return call(connection, method, arguments);
                });
    }

    private static Object call(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
