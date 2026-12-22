// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Properties;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

/**
 * The connections of the application account to the ledger schema, for the check of {@code setup} (see
 * {@link DriverDataSources#applicationAccountDataSource}): Spring's {@link SimpleDriverDataSource} for the registered driver,
 * whose connections all use the schema {@code ledger.schema.name}, folded the way PostgreSQL stores an unquoted identifier (JDBC
 * metadata tells the folding, as for the pool). The schema is chosen with {@code Connection.setSchema} on each connection, when
 * it is made and not before: the account may not be able to connect yet, which is what the check is for, so nothing is asked of
 * the database when this object is made. It holds no pool and no open connection.
 */
final class ApplicationAccountDataSource extends SimpleDriverDataSource {

    private final String schema;

    /** @param schema the schema of every connection; null is refused, a connection without it would use another schema */
    ApplicationAccountDataSource(Driver driver, String url, String username, @Nullable String password,
            @Nullable String schema) {
        super(driver, url);
        setUsername(username);
        setPassword(password);
        this.schema = Objects.requireNonNull(schema, "schema");
    }

    @NullMarked
    @Override
    protected Connection getConnectionFromDriver(Properties properties) throws SQLException {
        Connection connection = super.getConnectionFromDriver(properties);
        try {
            connection.setSchema(SchemaHistoryRepository.fold(connection.getMetaData(), schema));
            return connection;
        } catch (SQLException | RuntimeException failure) {
            // the connection is not handed out; a failure to close it is added to the reason
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }
}
