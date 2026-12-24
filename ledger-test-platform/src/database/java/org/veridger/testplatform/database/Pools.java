// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool.PoolInitializationException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The connection pools of the tests. Every pool is small, keeps no idle connection for long (a cached Spring context that is not in
 * use holds no connection after {@link #IDLE_TIMEOUT}), and states its time limits instead of inheriting the defaults of Hikari: a
 * test that waits for a connection fails within {@link #CONNECTION_TIMEOUT} with the name of the pool, it does not hang. Sessions run
 * in UTC with {@code synchronous_commit = off} (a test database loses nothing it needs when the server stops).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Pools {

    static final Duration CONNECTION_TIMEOUT = Duration.ofSeconds(10);
    static final Duration IDLE_TIMEOUT = Duration.ofSeconds(10);
    private static final AtomicInteger NUMBER = new AtomicInteger();

    static HikariDataSource open(DatabaseSettings settings, String database, String account, @Nullable String password, int size,
            String property) {
        return open(settings, database, account, password, size, property, "UTC");
    }

    /** As {@link #open(DatabaseSettings, String, String, String, int, String)} with the sessions in the time zone {@code zone}. */
    static HikariDataSource open(DatabaseSettings settings, String database, String account, @Nullable String password, int size,
            String property,
            String zone) {
        if (!zone.matches("[A-Za-z_/+\\-0-9]+")) {
            throw new IllegalArgumentException("not a time zone name: " + zone);
        }
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(settings.urlOf(database));
        config.setUsername(account);
        if (password != null) {
            config.setPassword(password);
        }
        config.setMaximumPoolSize(size);
        config.setMinimumIdle(0);
        config.setIdleTimeout(IDLE_TIMEOUT.toMillis());
        config.setConnectionTimeout(CONNECTION_TIMEOUT.toMillis());
        config.setConnectionInitSql("SET TIME ZONE '" + zone + "'; SET synchronous_commit = off");
        config.setPoolName("ledger-test-" + database + "-" + account + "-" + NUMBER.incrementAndGet());
        try {
            return new HikariDataSource(config);
        } catch (PoolInitializationException e) {
            throw new IllegalStateException("the test database cannot be used: account '" + account + "' (test property " + property
                    + ") cannot connect to " + settings.urlOf(database) + ": " + reasonOf(e), e);
        }
    }

    static String reasonOf(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        String sqlState = cause instanceof SQLException sql && sql.getSQLState() != null ? " SQLState " + sql.getSQLState() : "";
        return cause.getClass().getSimpleName() + sqlState + ": " + cause.getMessage();
    }
}
