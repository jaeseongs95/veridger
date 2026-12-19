// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/** A DataSource that records every SQL text that passes through it (test spy; the proxies are test-only). */
@NullMarked
public final class RecordingDataSource extends DelegatingDataSource {

    /** Puts the recording data source in place of the one Spring Boot configures. */
    public static final class Installer implements BeanPostProcessor {

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            return bean instanceof DataSource dataSource && !(bean instanceof RecordingDataSource)
                    ? new RecordingDataSource(dataSource) : bean;
        }
    }

    private final List<String> statements = new CopyOnWriteArrayList<>();

    public RecordingDataSource(DataSource target) {
        super(target);
    }

    /**
     * Closes what the target closes when its context ends (a pool that a context opened for itself, see
     * {@code TestDataSourceConfiguration}): the context sees this wrapper, not the target, when it looks for a close method.
     */
    public void close() throws Exception {
        if (getTargetDataSource() instanceof AutoCloseable closeable) {
            closeable.close();
        }
    }

    public List<String> statements() {
        return List.copyOf(statements);
    }

    public void clear() {
        statements.clear();
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(super.getConnection());
    }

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

    private static @Nullable Object invoke(Object target, Method method, Object @Nullable [] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
