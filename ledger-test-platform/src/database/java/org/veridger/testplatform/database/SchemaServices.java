// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.HistoryMilestoneFillRepository;
import org.veridger.database.repository.HistoryMilestoneRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaPlacementRepository;
import org.veridger.database.repository.SessionClockRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.TestTagFillRepository;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.database.schema.SchemaFileApplier;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaPlacement;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.schema.UtcSessionCheck;
import tools.jackson.databind.json.JsonMapper;

/**
 * The schema services of the product over a data source a test hands in, assembled by a small container of Spring: the product's
 * classes, the {@code @Transactional} of their methods through its proxy, and nothing that runs at startup.
 *
 * <p>A container lives as long as the service taken from it and is not closed: it opens nothing of its own, and closing it
 * would close the data source that was handed in, which stays the test's.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SchemaServices {

    private static final List<Class<?>> CLASSES = List.of(SchemaHistoryRepository.class, SchemaPlacementRepository.class,
            SessionClockRepository.class, DatabaseEncodingRepository.class, MigrationDataCheckRepository.class,
            HistoryMilestoneFillRepository.class, HistoryMilestoneRepository.class, TestTagFillRepository.class,
            IdAllocator.class, SqlBuilder.class, SchemaFileApplier.class, SchemaPlacement.class, SchemaMigrator.class,
            SchemaVerifier.class, UtcSessionCheck.class, GrantApplier.class);

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {
    }

    public static SchemaMigrator migrator(DataSource dataSource, SchemaProperties properties, Clock clock) {
        return service(SchemaMigrator.class, dataSource, properties, clock);
    }

    /**
     * One service of a container of its own.
     *
     * @param parts objects that the test hands in: the properties, the clock, or a replacement of one of the classes, which the
     *              container then does not make itself
     */
    public static <T> T service(Class<T> type, DataSource dataSource, Object... parts) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        // only what the asked service needs is made, so a test hands in no more than that
        context.addBeanFactoryPostProcessor(factory -> Arrays.stream(factory.getBeanDefinitionNames())
                .map(factory::getBeanDefinition).filter(bean -> bean.getRole() == 0)
                .forEach(bean -> bean.setLazyInit(true)));
        context.registerBean(DataSource.class, () -> dataSource);
        context.registerBean(JdbcClient.class, () -> JdbcClient.create(dataSource));
        context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(dataSource));
        context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(dataSource));
        context.registerBean(JsonMapper.class, () -> JsonMapper.builder().build());
        context.registerBean(GrantTemplate.class, GrantTemplate::packaged);
        Stream.of(parts).forEach(part -> context.getBeanFactory().registerSingleton(part.getClass().getName(), part));
        CLASSES.stream().filter(each -> Stream.of(parts).noneMatch(each::isInstance)).forEach(context::register);
        context.register(Transactions.class);
        context.refresh();
        return context.getBean(type);
    }
}
