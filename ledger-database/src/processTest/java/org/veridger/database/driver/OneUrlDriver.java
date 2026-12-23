// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * A driver that a process test puts into a jar of its own and registers: it accepts one URL and connects to nothing. It uses
 * only classes of the JDK, so it loads in the isolated class loader of {@link DriverLoader}, whose parent is the platform loader.
 */
public final class OneUrlDriver implements Driver {

    /** The one URL it accepts. */
    public static final String URL = "jdbc:one-url:test";

    @Override
    public @Nullable Connection connect(String url, Properties info) {
        return null;
    }

    @Override
    public boolean acceptsURL(String url) {
        return URL.equals(url);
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
        throw new SQLFeatureNotSupportedException("no logger");
    }
}
