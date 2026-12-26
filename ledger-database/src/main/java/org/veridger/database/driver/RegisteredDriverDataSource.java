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
 * The connections of one account through the registered driver: Spring's {@link SimpleDriverDataSource}, whose connections all use
 * the schema {@code ledger.schema.name}, folded the way PostgreSQL stores an unquoted identifier (JDBC metadata tells the folding).
 * It holds no pool and no open connection: the pool of the ledger takes its connections from it, and the check of {@code setup}
 * uses it as it is ({@link DriverDataSources#applicationAccountDataSource}).
 *
 * <p>The schema is chosen with {@code Connection.setSchema} when a connection is made. The driver hands it out in auto-commit mode,
 * so the choice is not part of a transaction. The pool turns that mode off afterwards; a schema that the pool chose itself would be
 * taken back by the first rollback of the connection.
 */
final class RegisteredDriverDataSource extends SimpleDriverDataSource {

    private final String schema;

    /** @param schema the schema of every connection; null is refused, a connection without it would use another schema */
    RegisteredDriverDataSource(Driver driver, String url, String username, @Nullable String password,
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
