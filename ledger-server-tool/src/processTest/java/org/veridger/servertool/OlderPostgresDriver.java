// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * A JDBC driver that plays a PostgreSQL server of version {@value #VERSION}, for a test that registers it as the driver of the
 * ledger. Its connections answer what a pool and a check of the product ask; a connection that is asked for a statement fails, so
 * a program that would change this database ends with that failure and not with the refusal of the version. The product loads the
 * class from a jar on its own, so it uses the classes of the JDK only.
 */
public class OlderPostgresDriver implements Driver {

    public static final String VERSION = "17.4";
    private static final Set<String> STATEMENTS = Set.of("createStatement", "prepareStatement", "prepareCall");

    @Override
    public @Nullable Connection connect(String url, Properties info) {
        return acceptsURL(url) ? connection() : null;
    }

    private static Connection connection() {
        Map<String, Object> product = Map.of("getDatabaseProductName", "PostgreSQL", "getDatabaseProductVersion", VERSION,
                "getDatabaseMajorVersion", 17);
        Map<String, Object> connection = Map.of("isValid", true, "getMetaData", proxy(DatabaseMetaData.class,
                (_, method, _) -> answer(product, method)));
        return proxy(Connection.class, (_, method, _) -> {
            if (STATEMENTS.contains(method.getName())) {
                throw new SQLException("a statement was asked for");
            }
            return answer(connection, method);
        });
    }

    /** The answer that is given for the method, and for every other method the empty value of its type. */
    private static @Nullable Object answer(Map<String, Object> answers, Method method) {
        Object given = answers.get(method.getName());
        if (given != null) {
            return given;
        }
        if (method.getReturnType() == boolean.class) {
            return false;
        }
        return method.getReturnType() == int.class ? 0 : null;
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(OlderPostgresDriver.class.getClassLoader(), new Class<?>[] {type}, handler));
    }

    @Override
    public boolean acceptsURL(String url) {
        return url.startsWith("jdbc:postgresql:");
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
        return new DriverPropertyInfo[0];
    }

    @Override
    public int getMajorVersion() {
        return 1;
    }

    @Override
    public int getMinorVersion() {
        return 0;
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException();
    }
}
