// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Objects;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * The PostgreSQL driver with a count of its loads: the class of the jar that {@link CountingDriverJar} makes, never made from
 * the test class path. The loader of the product makes a new class loader for every load and creates the driver in it, so each
 * creation of this class is one load. It counts itself in a system property named by the key that its jar holds. There is one key
 * per jar, so tests that run at the same time do not count each other. The property also holds the place it was loaded from (the
 * private copy of the load). A jar whose key says so refuses to be made after it counted: a load that fails after the jar was read.
 *
 * <p>It uses only classes of the JDK and of its own jar, which holds the PostgreSQL driver it hands every call to.
 */
public final class CountingDriver implements Driver {

    /** The resource of the jar that holds the key. */
    static final String KEY_RESOURCE = "veridger-counting-driver.key";
    /** The start of a key whose driver refuses to be made. */
    static final String REFUSING = "refusing:";
    /** The start of the name of the system property that counts the loads of one jar. */
    static final String LOADS = "veridger.test.driver-loads.";

    private final Driver delegate;

    public CountingDriver() {
        String key = key();
        boolean refusing = key.startsWith(REFUSING);
        String id = refusing ? key.substring(REFUSING.length()) : key;
        String copy = String.valueOf(CountingDriver.class.getProtectionDomain().getCodeSource().getLocation());
        System.getProperties().merge(LOADS + id, copy, (before, added) -> before + "\n" + added);
        if (refusing) {
            throw new IllegalStateException("this driver counts its load and then refuses to be made");
        }
        delegate = new org.postgresql.Driver();
    }

    private static String key() {
        try (InputStream in = Objects.requireNonNull(CountingDriver.class.getClassLoader().getResourceAsStream(KEY_RESOURCE),
                KEY_RESOURCE)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        return delegate.connect(url, info);
    }

    @Override
    public boolean acceptsURL(String url) throws SQLException {
        return delegate.acceptsURL(url);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) throws SQLException {
        return delegate.getPropertyInfo(url, info);
    }

    @Override
    public int getMajorVersion() {
        return delegate.getMajorVersion();
    }

    @Override
    public int getMinorVersion() {
        return delegate.getMinorVersion();
    }

    @Override
    public boolean jdbcCompliant() {
        return delegate.jdbcCompliant();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }
}
