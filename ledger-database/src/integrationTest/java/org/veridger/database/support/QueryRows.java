// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.database.schema.GrantApplier;

/** Rows and table rights read as text, for the tests that compare a database before and after an upgrade. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class QueryRows {

    private static final Pattern GRANT_LINE = Pattern.compile(
            "GRANT ((?:SELECT|INSERT|UPDATE|DELETE|MAINTAIN)(?:, (?:SELECT|INSERT|UPDATE|DELETE|MAINTAIN))*) "
                    + "ON ([a-z][a-z0-9_]{0,29}) TO \\$\\{dml_account};");
    private static final Pattern ACCOUNT_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,29}");

    @RequiredArgsConstructor
    private enum Privilege {
        SELECT("DO $$ BEGIN EXECUTE format('GRANT SELECT ON %I.%I TO %I', "
                + "current_schema(), current_setting('ledger.grant_table'), current_setting('ledger.grant_account')); END $$"),
        INSERT("DO $$ BEGIN EXECUTE format('GRANT INSERT ON %I.%I TO %I', "
                + "current_schema(), current_setting('ledger.grant_table'), current_setting('ledger.grant_account')); END $$"),
        UPDATE("DO $$ BEGIN EXECUTE format('GRANT UPDATE ON %I.%I TO %I', "
                + "current_schema(), current_setting('ledger.grant_table'), current_setting('ledger.grant_account')); END $$"),
        DELETE("DO $$ BEGIN EXECUTE format('GRANT DELETE ON %I.%I TO %I', "
                + "current_schema(), current_setting('ledger.grant_table'), current_setting('ledger.grant_account')); END $$"),
        MAINTAIN("DO $$ BEGIN EXECUTE format('GRANT MAINTAIN ON %I.%I TO %I', "
                + "current_schema(), current_setting('ledger.grant_table'), current_setting('ledger.grant_account')); END $$");

        private final String sql;
    }

    /** Each row of {@code query} as its column values in order, joined with {@code separator}. */
    public static List<String> rows(JdbcClient.StatementSpec query, String separator) {
        return query.query((rs, _) -> {
            List<String> values = new ArrayList<>();
            for (int column = 1; column <= rs.getMetaData().getColumnCount(); column++) {
                values.add(rs.getString(column));
            }
            return String.join(separator, values);
        }).list();
    }

    /** Each row of {@code query} as {@code column=value} pairs in column order, joined with commas. */
    public static List<String> namedRows(JdbcClient.StatementSpec query) {
        return query.query((rs, _) -> {
            ResultSetMetaData meta = rs.getMetaData();
            List<String> values = new ArrayList<>();
            for (int column = 1; column <= meta.getColumnCount(); column++) {
                values.add(meta.getColumnName(column) + "=" + rs.getString(column));
            }
            return String.join(",", values);
        }).list();
    }

    /** Runs {@code migration} and asserts that the table rights of {@code account} in {@code schema} are still {@code before}. */
    public static void assertGrantsNothing(Runnable migration, JdbcClient owner, String schema, String account,
            Map<String, TreeSet<String>> before) {
        migration.run();
        assertThat(rights(owner, schema, account)).as("the migration grants nothing").isEqualTo(before);
    }

    /**
     * Gives {@code account} what it had in an installation of the version that {@code schema} is at: the use of the schema and the
     * lines of the grant template for its tables that satisfy {@code includeTable}. Answers the table rights it then has.
     */
    public static Map<String, TreeSet<String>> grantAsInstalled(UpgradeSchema schema, String account,
            Predicate<String> includeTable) {
        schema.allowUsage(account);
        DataSource owner = schema.dataSource();
        grantExisting(owner, account, includeTable);
        return rights(JdbcClient.create(owner), schema.name(), account);
    }

    /** The table rights of {@code account} in {@code schema}, per table, as sorted privilege names. */
    public static Map<String, TreeSet<String>> rights(JdbcClient owner, String schema, String account) {
        Map<String, TreeSet<String>> rights = new TreeMap<>();
        owner.sql("SELECT table_name, privilege_type FROM information_schema.role_table_grants "
                + "WHERE table_schema = :schema AND grantee = :account")
                .param("schema", schema).param("account", account)
                .query((rs, _) -> rights.computeIfAbsent(rs.getString(1), _ -> new TreeSet<>())
                        .add(rs.getString(2)))
                .list();
        return rights;
    }

    /**
     * Applies packaged {@code dml-grants.sql} statements for tables that currently exist in {@code current_schema()}
     * and satisfy {@code includeTable}, binding every identifier through transaction-local settings and constant SQL.
     */
    public static void grantExisting(DataSource owner, @Nullable String account, Predicate<String> includeTable) {
        if (account == null || !ACCOUNT_NAME.matcher(account).matches()) {
            throw new IllegalArgumentException("not a plain account name: " + account);
        }
        String template;
        try {
            template = new ClassPathResource(GrantApplier.TEMPLATE, QueryRows.class.getClassLoader())
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read grant template", e);
        }
        JdbcClient jdbc = JdbcClient.create(owner);
        String grantee = account.toLowerCase(Locale.ROOT);
        new TransactionTemplate(new DataSourceTransactionManager(owner)).executeWithoutResult(_ -> {
            Set<String> existing = Set.copyOf(jdbc.sql("SELECT table_name FROM information_schema.tables "
                    + "WHERE table_schema = current_schema()").query(String.class).list());
            jdbc.sql("SELECT set_config('ledger.grant_account', :account, true)")
                    .param("account", grantee).query(String.class).single();
            for (String line : template.lines().toList()) {
                Matcher grant = GRANT_LINE.matcher(line.strip());
                if (!grant.matches()) {
                    continue;
                }
                String table = grant.group(2);
                if (!existing.contains(table) || !includeTable.test(table)) {
                    continue;
                }
                jdbc.sql("SELECT set_config('ledger.grant_table', :table, true)")
                        .param("table", table).query(String.class).single();
                for (String token : grant.group(1).split(", ")) {
                    jdbc.sql(Privilege.valueOf(token).sql).update();
                }
            }
        });
    }
}
