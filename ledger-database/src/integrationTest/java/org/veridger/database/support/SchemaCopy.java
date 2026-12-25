// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.util.Objects;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;
import org.veridger.testplatform.database.TestDatabases;
import org.veridger.testplatform.database.TestSql;

/**
 * The tables of a test in a database of its own, copied from a template: those of every shipped schema file ({@link #latest()}), or
 * for a test of an upgrade those of the files up to a version, as the release that shipped them left it ({@link #at(int)}; the test
 * then applies the later files itself). The application account has no right on them until the test gives it one. {@link #close()}
 * drops the database.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class SchemaCopy implements AutoCloseable {

    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,62}");

    private final ClonedDatabase copy;

    /** The tables that every shipped file made: those of an installation of this build. */
    public static SchemaCopy latest() {
        return new SchemaCopy(TestDatabases.shared().newDatabase());
    }

    /** The tables that the shipped files up to the version {@code last} made. */
    public static SchemaCopy at(int last) {
        return new SchemaCopy(TestDatabases.shared().newDatabaseAt(last));
    }

    /** The name of the schema of the tables. */
    public String name() {
        return Objects.requireNonNull(copy.schema(), "copy schema");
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
    public void allowUsage(String account) {
        change("GRANT USAGE ON SCHEMA %1$I TO %3$I", "", account);
    }

    /** Takes the right to see the schema from {@code account}. */
    public void revokeUsage(String account) {
        change("REVOKE USAGE ON SCHEMA %1$I FROM %3$I", "", account);
    }

    /** Gives {@code account} {@code SELECT} on one table. */
    public void grantSelect(String account, String table) {
        change("GRANT SELECT ON %1$I.%2$I TO %3$I", requireName(table), account);
    }

    /** Takes {@code SELECT} on one table from {@code account}. */
    public void revokeSelect(String account, String table) {
        change("REVOKE SELECT ON %1$I.%2$I FROM %3$I", requireName(table), account);
    }

    /** Runs a statement about a right as the owner: {@code %1$I} is the schema, {@code %2$I} the table and {@code %3$I} the account. */
    private void change(String right, String table, String account) {
        String grantee = requireName(account);
        DataSource owner = copy.owner();
        JdbcClient jdbc = TestSql.client(owner);
        new TransactionTemplate(new DataSourceTransactionManager(owner)).executeWithoutResult(_ -> {
            jdbc.sql("SELECT set_config('ledger.right', ?, true) || set_config('ledger.schema', ?, true) "
                    + "|| set_config('ledger.table', ?, true) || set_config('ledger.grantee', lower(?), true)")
                    .params(right, name(), table, grantee).query(String.class).single();
            jdbc.sql("""
                    DO $$
                    BEGIN
                      EXECUTE format(current_setting('ledger.right'), current_setting('ledger.schema'),
                        current_setting('ledger.table'), current_setting('ledger.grantee'));
                    END
                    $$
                    """).update();
        });
    }

    private static String requireName(String name) {
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("not a plain name: " + name);
        }
        return name;
    }

    @Override
    public void close() {
        copy.close();
    }
}
