// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.fixture;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.jdbc.LedgerJdbcConfiguration;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.migrate1x.database.LegacyRow;
import org.veridger.migrate1x.database.LegacySourceWiring;
import org.veridger.migrate1x.database.LegacyTable;
import org.veridger.testplatform.database.ClonedDataSourceConfiguration;
import org.veridger.migrate1x.database.LegacyTargetRepository;

/**
 * The write side of the legacy import that fails when it is asked to write one table, or that changes one value (MIG-010,
 * MIG-019). A test configuration ({@link Replacement}) that a test adds to its context on purpose; no scan finds it.
 */
public class MisbehavingTarget extends LegacyTargetRepository {

    private final AtomicReference<@Nullable LegacyTable> failAt = new AtomicReference<>();
    private final AtomicReference<Boolean> tamper = new AtomicReference<>(false);
    private int inserted;

    public MisbehavingTarget(JdbcClient jdbc, JdbcTemplate batchJdbc, DataSource dataSource, SqlBuilder sqlBuilder) {
        super(jdbc, batchJdbc, dataSource, sqlBuilder);
    }

    public void failAt(@Nullable LegacyTable table) {
        failAt.set(table);
    }

    public void tamper(boolean on) {
        tamper.set(on);
    }

    public int inserted() {
        return inserted;
    }

    @Override
    public void insertAll(LegacyTable table, List<LegacyRow> rows) {
        if (table == failAt.get()) {
            throw new IllegalStateException("injected failure when " + table + " is written");
        }
        inserted += rows.size();
        if (tamper.get() && table == LegacyTable.DEFECT) {
            super.insertAll(table, rows.stream().map(MisbehavingTarget::tampered).toList());
        } else {
            super.insertAll(table, rows);
        }
    }

    private static LegacyRow tampered(LegacyRow row) {
        if (!"OLD-D-0003".equals(row.text("id"))) {
            return row;
        }
        Map<String, @Nullable Object> changed = new LinkedHashMap<>(row.values());
        changed.put("title", "tampered");
        return new LegacyRow(changed);
    }

    /**
     * Puts the misbehaving write side in place of the real one, on what the real one is made of in the import context
     * ({@code ImportRunners}): the ledger's {@code JdbcClient} ({@link LegacySourceWiring}), Spring Boot's {@link JdbcTemplate}
     * ({@link JdbcTemplateAutoConfiguration}), the copied ledger database ({@link ClonedDataSourceConfiguration}) and the
     * {@link SqlBuilder} of the ledger's JDBC setup ({@link LedgerJdbcConfiguration}). The import context imports the same classes,
     * and Spring registers each of them once.
     */
    @Configuration(proxyBeanMethods = false)
    @Import({LegacySourceWiring.class, ClonedDataSourceConfiguration.class, LedgerJdbcConfiguration.class})
    @ImportAutoConfiguration(JdbcTemplateAutoConfiguration.class)
    public static class Replacement {

        @Bean
        @Primary
        MisbehavingTarget misbehavingTarget(JdbcClient jdbc, JdbcTemplate batchJdbc, DataSource dataSource,
                SqlBuilder sqlBuilder) {
            return new MisbehavingTarget(jdbc, batchJdbc, dataSource, sqlBuilder);
        }
    }
}
