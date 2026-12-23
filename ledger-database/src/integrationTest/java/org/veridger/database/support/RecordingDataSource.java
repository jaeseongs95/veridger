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
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/** A DataSource that records every SQL text and every parameter binding that passes through it (test spy). */
public final class RecordingDataSource extends DelegatingDataSource {

    /** One bound parameter: the statement text, the JDBC setter used and the Java type of the value. */
    public record Binding(String sql, String setter, @Nullable Class<?> type) {
    }

    // adding is constant time (writing 100,000 rows binds millions of parameters); reading copies under the lock
    private final List<String> statements = Collections.synchronizedList(new ArrayList<>());
    private final List<Binding> bindings = Collections.synchronizedList(new ArrayList<>());
    /** The values last bound to each statement by their index: of many rows written, only the last one is kept. */
    private final Map<String, Map<Integer, Object>> values = new ConcurrentHashMap<>();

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

    /** The values last bound to {@code sql} that are not null, by their index, to run the same statement once more. */
    public Map<Integer, Object> valuesOf(String sql) {
        return Map.copyOf(values.getOrDefault(sql, Map.of()));
    }

    public void clear() {
        statements.clear();
        bindings.clear();
        values.clear();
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
                        remember(sql, method.getName(), args[0], value);
                    }
                    return invoke(statement, method, args);
                });
    }

    private void remember(String sql, String setter, @Nullable Object index, @Nullable Object value) {
        if (index instanceof Integer position) {
            Map<Integer, Object> bound = values.computeIfAbsent(sql, _ -> new ConcurrentHashMap<>());
            if (value == null || "setNull".equals(setter)) {
                bound.remove(position);
            } else {
                bound.put(position, value);
            }
        }
    }

    private static @Nullable Object invoke(Object target, java.lang.reflect.Method method,
            @Nullable Object @Nullable [] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            // rethrown unchanged: a proxy must show the caller the exception that the real call threw, not the reflection wrapper
            throw e.getCause();
        }
    }
}
