// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import java.sql.DatabaseMetaData;
import java.util.List;
import java.util.Objects;

/**
 * Builds the pool from a registered driver: {@code Driver} -> {@link SimpleDriverDataSource} -> Hikari. The
 * {@code DriverManager} is not involved, so the driver of the registered jar is the one that connects.
 *
 * <p>Why the pool is assembled here and not by Spring Boot (principle 4.1, "the {@code DataSource} and the pool come from
 * Boot's autoconfiguration"): Boot builds a Hikari pool from {@code spring.datasource.*}, which names a driver class that
 * Boot loads from the application class path. The driver of this product is a jar that the user registers at run time and
 * that lives in an isolated class loader ({@link DriverLoader}). So the {@link java.sql.Driver} instance is handed to
 * {@link SimpleDriverDataSource} (Spring's own {@code DataSource} for a given driver). That one is handed to Hikari, which
 * Boot would have used too. The pool settings are the ones of {@code ledger.jdbc.*}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DriverDataSources {

    /**
     * The pool is made ready after the product of its connections is checked against the configured JDBC URL
     * ({@link #requireConfiguredProduct}); a pool that fails the check is closed.
     *
     * @param schema the schema every connection uses. It need not exist yet (the migrator creates it through this pool):
     *               a connection names it with
     *               {@code Connection.setSchema} ({@link RegisteredDriverDataSource}), which on PostgreSQL is
     *               {@code SET SESSION search_path} and takes a schema that is not there yet; PostgreSQL's documentation says
     *               "The first schema in the search path that exists is the default location for creating new objects"
     *               (<a href="https://www.postgresql.org/docs/current/ddl-schemas.html">https://www.postgresql.org/docs/current/ddl-schemas.html</a>)
     */
    public static HikariDataSource create(RegisteredDriver registered, LedgerJdbcProperties properties,
            String schema) {
        Objects.requireNonNull(schema, "schema");
        // a registration written by hand cannot make the embedded database the ledger database either
        EmbeddedDatabaseRefusal.require(properties.url(), registered.driver().getClass().getName());
        registered.requireAccepts(properties.url());
        // before the first connection
        SqlBuilder.requirePostgreSqlUrl(properties.url());
        RegisteredDriverDataSource connections = new RegisteredDriverDataSource(registered.driver(), properties.url(),
                properties.username(), properties.password(), schema);
        requireConnection(connections);
        // principle 3.9: the one place that makes the pool; only @Bean methods call this factory (the one of
        // LedgerDataSourceConfiguration, and the one of a command line tool that has a second data source), and the
        // container closes what they return (destroyMethod = "close")
        HikariDataSource pool = new HikariDataSource(poolOf(connections, properties));
        boolean ready = false;
        try {
            requireConfiguredProduct(pool, properties.url());
            ready = true;
            return pool;
        } finally {
            if (!ready) {
                pool.close();
            }
        }
    }

    /** The settings of the pool of the ledger. */
    private static HikariConfig poolOf(DataSource connections, LedgerJdbcProperties properties) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("ledger");
        config.setDataSource(connections);
        config.setMaximumPoolSize(properties.poolSize());
        Integer minimumIdle = properties.minimumIdle();
        if (minimumIdle != null) {
            config.setMinimumIdle(minimumIdle);
        }
        config.setConnectionTimeout(properties.connectionTimeoutMs());
        config.setIdleTimeout(properties.idleTimeoutMs());
        // Always apply keepaliveTime (including 0) because HikariCP 7 defaults keepaliveTime to 120,000 ms.
        config.setKeepaliveTime(properties.keepaliveTimeMs());
        // The row-lock and conditional-update logic of the services is written for READ_COMMITTED. So it is asked for by the
        // JDBC standard name and not left to the default of the server, which a server or a driver setting can change.
        // A service that needs another isolation level declares it on its @Transactional method.
        config.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        // nothing is written but in a transaction: a write that has none is rolled back when its connection returns to the pool,
        // and is not committed statement by statement
        config.setAutoCommit(false);
        return config;
    }

    /**
     * Refuses a configured JDBC URL that does not name PostgreSQL, the one database the ledger runs on so far
     * ({@link SqlBuilder}), a pool whose connections report another product than the URL names, and a PostgreSQL server that is
     * too old.
     *
     * @throws InfrastructureException DATABASE_PRODUCT_UNSUPPORTED, DATABASE_PRODUCT_MISMATCH, DATABASE_VERSION_TOO_OLD, or
     *         INTERNAL_ERROR when the product cannot be read
     */
    public static void requireConfiguredProduct(DataSource dataSource, String jdbcUrl) {
        SqlBuilder.requireSame(jdbcUrl,
                SchemaHistoryRepository.inspect(dataSource, DatabaseMetaData::getDatabaseProductName));
        SqlBuilder.requireSupportedVersion(SchemaHistoryRepository.inspect(dataSource, DatabaseMetaData::getDatabaseMajorVersion),
                SchemaHistoryRepository.inspect(dataSource, DatabaseMetaData::getDatabaseProductVersion));
    }

    /**
     * The connections of the application account for the check of {@code setup}: a separate data source of that account (no
     * pool, one connection per use) through the registered driver, used while the run itself is connected as another account
     * (the owner account). A second data source is genuinely needed here (principle 3.9): the point of the check is to connect as
     * the application account, which the ledger data source of the run, connected as the owner account, cannot do. It is called
     * from the {@code @Bean} method of the one holder ({@code ApplicationAccountAccess}), holds no pool and no open connection
     * ({@link RegisteredDriverDataSource} connects at each call), so there is nothing for the container to close.
     *
     * @param application the settings of the application account ({@code ledger.jdbc.*} without the owner account of the run)
     * @param schema      the schema every connection uses
     */
    public static DataSource applicationAccountDataSource(RegisteredDriver registered, LedgerJdbcProperties application,
            String schema) {
        Objects.requireNonNull(schema, "schema");
        EmbeddedDatabaseRefusal.require(application.url(), registered.driver().getClass().getName());
        registered.requireAccepts(application.url());
        SqlBuilder.requirePostgreSqlUrl(application.url());
        return new RegisteredDriverDataSource(registered.driver(), application.url(), application.username(),
                application.password(), schema);
    }

    /** Fails with DRIVER_INVALID unless a connection can be made, before the pool tries. */
    private static void requireConnection(DataSource connections) {
        try {
            SchemaHistoryRepository.inspect(connections, DatabaseMetaData::getDatabaseProductName);
        } catch (DataAccessException | InfrastructureException e) {
            // a refused connection (Spring DataAccessException) or an unreadable metadata (INTERNAL_ERROR); the message of a
            // driver may name the server and the account, so it stays with the cause and out of the text of the failure
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_CANNOT_CONNECT.text()), e);
        }
    }
}
