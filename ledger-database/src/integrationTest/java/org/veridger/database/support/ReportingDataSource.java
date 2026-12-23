// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * A DataSource stub whose connection reports a given database product name (and version), and the metadata stub that answers it (a test
 * can count the asks). Nothing else of the connection works: it is for the code that resolves the product of a connection.
 */
public record ReportingDataSource(DataSource source, DatabaseMetaData metaData) {

    /** A DataSource whose connection reports {@code product} as its database product name. */
    public static ReportingDataSource of(String product) throws SQLException {
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.getDatabaseProductName()).thenReturn(product);
        return new ReportingDataSource(source, metaData);
    }

    /** A DataSource whose connection reports PostgreSQL of this major version, and {@code <major>.4} as the whole version. */
    public static ReportingDataSource postgres(int major) throws SQLException {
        ReportingDataSource database = of("PostgreSQL");
        when(database.metaData().getDatabaseMajorVersion()).thenReturn(major);
        when(database.metaData().getDatabaseProductVersion()).thenReturn(major + ".4");
        return database;
    }
}
