// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/** A DataSource that records every SQL text and every parameter binding that passes through it (test spy). */
public final class RecordingDataSource extends DelegatingDataSource {

    /** One bound parameter: the statement text, the JDBC setter used and the Java type of the value. */
    public record Binding(String sql, String setter, @Nullable Class<?> type) {
    }

    // adding is constant time (a write of 100,000 rows binds millions of parameters); reading copies under the lock
    private final List<String> statements = Collections.synchronizedList(new ArrayList<>());
    private final List<Binding> bindings = Collections.synchronizedList(new ArrayList<>());

    public RecordingDataSource(DataSource target) {
        super(target);
    }

    public List<String> statements() {
        synchronized (statements) {
            return List.copyOf(statements);
        }
    }

    public List<Binding> bindings() {
        synchronized (bindings) {
            return List.copyOf(bindings);
        }
    }

    public void clear() {
        statements.clear();
        bindings.clear();
    }

    @NullMarked
    @Override
    public Connection getConnection() throws SQLException {
        return wrap(super.getConnection());
    }

    @NullMarked
    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrap(super.getConnection(username, password));
    }

    private Connection wrap(Connection connection) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (_, method, args) -> {
                    Object result = invoke(connection, method, args);
                    if ("prepareStatement".equals(method.getName()) && args != null && args[0] instanceof String sql) {
                        statements.add(sql);
                        return wrapPrepared(Objects.requireNonNull((PreparedStatement) result, "prepareStatement"), sql);
                    }
                    if ("createStatement".equals(method.getName()) && result instanceof Statement statement) {
                        return wrapStatement(statement);
                    }
                    return result;
                });
    }

    private Statement wrapStatement(Statement statement) {
        return (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(), new Class<?>[] {Statement.class},
                (_, method, args) -> {
                    if (method.getName().startsWith("execute") && args != null && args.length > 0
                            && args[0] instanceof String sql) {
                        statements.add(sql);
                    }
                    return invoke(statement, method, args);
                });
    }

    private PreparedStatement wrapPrepared(PreparedStatement statement, String sql) {
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class}, (_, method, args) -> {
                    if (method.getName().startsWith("set") && args != null && args.length >= 2) {
                        Object value = args[1];
                        bindings.add(new Binding(sql, method.getName(), value == null ? null : value.getClass()));
                    }
                    return invoke(statement, method, args);
                });
    }

    private static @Nullable Object invoke(Object target, java.lang.reflect.Method method,
            @Nullable Object @Nullable [] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            // rethrown unchanged: a proxy must show the caller the exception of the real call, not the reflection wrapper
            throw e.getCause();
        }
    }
}
