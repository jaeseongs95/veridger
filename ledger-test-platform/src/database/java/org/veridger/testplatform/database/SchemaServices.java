// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.time.Clock;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.HistoryMilestoneFillRepository;
import org.veridger.database.repository.HistoryMilestoneRepository;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaPlacementRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.TestTagFillRepository;
import org.veridger.database.schema.SchemaFileApplier;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaPlacement;
import org.veridger.database.schema.SchemaProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * The product's migrator over a data source the tests hand in, without a Spring context. The container of the product makes these
 * objects ({@code LedgerSchemaConfiguration}); here they are put together the same way, and {@link SchemaFileApplier} is called through
 * the transaction interceptor of Spring over the {@code @Transactional} of its method, exactly as the proxy of the container does, so a
 * schema file and its history row are one transaction here too. The data source decides the schema; nothing here picks one.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SchemaServices {

    public static SchemaMigrator migrator(DataSource dataSource, SchemaProperties properties, Clock clock) {
        SqlBuilder sqlBuilder = new SqlBuilder(dataSource);
        SchemaHistoryRepository history = new SchemaHistoryRepository(JdbcClient.create(dataSource), dataSource);
        JdbcClient jdbc = JdbcClient.create(dataSource);
        ProxyFactory proxy = new ProxyFactory(new SchemaFileApplier(dataSource, history,
                new MigrationDataCheckRepository(jdbc, sqlBuilder), new HistoryMilestoneFillRepository(jdbc,
                        new HistoryMilestoneRepository(jdbc, new JdbcTemplate(dataSource)), JsonMapper.builder().build()),
                new TestTagFillRepository(jdbc, new JdbcTemplate(dataSource))));
        proxy.setProxyTargetClass(true);
        // typed as TransactionManager on purpose: the overload for a PlatformTransactionManager is the deprecated one
        TransactionManager transactions = new DataSourceTransactionManager(dataSource);
        proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        SchemaFileApplier applier = (SchemaFileApplier) proxy.getProxy(SchemaServices.class.getClassLoader());
        ProxyFactory placementProxy = new ProxyFactory(
                new SchemaPlacement(new SchemaPlacementRepository(JdbcClient.create(dataSource))));
        placementProxy.setProxyTargetClass(true);
        placementProxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        SchemaPlacement placement = (SchemaPlacement) placementProxy.getProxy(SchemaServices.class.getClassLoader());
        return new SchemaMigrator(history, applier, placement, new PathMatchingResourcePatternResolver(), properties, clock,
                sqlBuilder, new DatabaseEncodingRepository(JdbcClient.create(dataSource), sqlBuilder),
                new MigrationDataCheckRepository(jdbc, sqlBuilder));
    }
}
