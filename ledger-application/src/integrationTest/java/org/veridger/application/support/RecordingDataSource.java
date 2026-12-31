// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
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

    // adding is constant time however many statements a test runs; reading copies under the lock
    private final List<String> statements = Collections.synchronizedList(new ArrayList<>());

    private volatile Consumer<String> watcher = _ -> {
    };

    public RecordingDataSource(DataSource target) {
        super(target);
    }

    public List<String> statements() {
        synchronized (statements) {
            return List.copyOf(statements);
        }
    }

    /** Tells {@code watcher} of every statement from now on, before it runs; a test puts a silent one back. */
    public void watch(Consumer<String> watcher) {
        this.watcher = watcher;
    }

    private void record(String sql) {
        statements.add(sql);
        watcher.accept(sql);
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
                        record(sql);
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
                        record(sql);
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
