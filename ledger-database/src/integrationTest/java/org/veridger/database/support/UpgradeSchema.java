// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;
import org.veridger.testplatform.database.TestDatabases;

/**
 * The tables of a test of an upgrade: a database of its own that the shipped schema files up to a version made, as the release that
 * shipped them left it (a copy of the template of that version, {@link TestDatabases#newDatabaseAt(int)}). The test then applies the
 * later files itself. {@link #close()} drops the database.
 */
public final class UpgradeSchema implements AutoCloseable {

    private static final Pattern ACCOUNT = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,62}");

    private final ClonedDatabase copy;

    private UpgradeSchema(ClonedDatabase copy) {
        this.copy = copy;
    }

    /** The tables that the shipped files up to the version {@code last} made. */
    public static UpgradeSchema at(int last) {
        return new UpgradeSchema(TestDatabases.shared().newDatabaseAt(last));
    }

    /** The name of the schema of the tables. */
    public String name() {
        return Objects.requireNonNull(copy.schema(), "copy schema");
    }

    /** The JDBC URL of the database (for the code under test that connects by itself). */
    public String url() {
        return copy.url();
    }

    /** The owner account's connections, all in the schema of the tables. */
    public DataSource dataSource() {
        return new SchemaDataSource(copy.owner(), name());
    }

    /** The application account's connections, all in the schema of the tables; the account sees what the test grants it. */
    public DataSource app() {
        return new SchemaDataSource(copy.app(), name());
    }

    /** Lets {@code account} see the schema ({@code USAGE}): the step of the DBMS that the grant template leaves to the operator. */
    public UpgradeSchema allowUsage(String account) {
        if (!ACCOUNT.matcher(account).matches()) {
            throw new IllegalArgumentException("not a plain account name: " + account);
        }
        try (Connection connection = copy.owner().getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement setSchema = connection.prepareStatement(
                        "SELECT set_config('ledger.schema', ?, true)")) {
                    setSchema.setString(1, name());
                    setSchema.execute();
                }
                try (PreparedStatement setGrantee = connection.prepareStatement(
                        "SELECT set_config('ledger.grantee', lower(?), true)")) {
                    setGrantee.setString(1, account);
                    setGrantee.execute();
                }
                try (Statement grant = connection.createStatement()) {
                    grant.execute("""
                            DO $$
                            BEGIN
                              EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I',
                                current_setting('ledger.schema'), current_setting('ledger.grantee'));
                            END
                            $$
                            """);
                }
                connection.commit();
            } catch (SQLException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("failed to grant USAGE on schema " + name() + " to " + account, e);
        }
        return this;
    }

    @Override
    public void close() {
        copy.close();
    }
}
