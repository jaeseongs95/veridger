// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.CriterionVersionLinkRepository;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.ProjectVersionIdRepair;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaPlacementRepository;
import org.veridger.database.repository.SessionClockRepository;
import org.veridger.database.repository.SqlBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

/**
 * The schema services: the migrator, the service that applies one file, the schema placement service and the grant applier
 * (for the operator's CLI), the verifier and the UTC check (for the applications). They are components of this package, found
 * by the scan below, together with the repositories they read and write through ({@link SchemaHistoryRepository},
 * {@link SchemaPlacementRepository}, {@link SessionClockRepository}, {@link DatabaseEncodingRepository},
 * {@link MigrationDataCheckRepository}, {@link ProjectVersionIdRepair}, {@link CriterionVersionLinkRepository} and the
 * {@link IdAllocator} that numbers its history rows) and the {@link SqlBuilder} whose dialect names the long text type and the encoding probe (the same classes the scan of the repository package finds, with the
 * same bean names, so an application that has both scans gets each once). Nothing runs at startup here: the startup guard ({@link SchemaGuard}) is left out of the scan on purpose, and is
 * added by {@link LedgerSchemaGuardConfiguration} for the applications that want it. The {@code JdbcClient}, the
 * {@code DataSource} and the transaction manager are the ones of the application (Spring Boot).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SchemaProperties.class)
@ComponentScan(basePackageClasses = SchemaMigrator.class, excludeFilters = @ComponentScan.Filter(
        type = FilterType.ASSIGNABLE_TYPE, classes = {SchemaGuard.class, LedgerSchemaGuardConfiguration.class}))
@ComponentScan(basePackageClasses = SchemaHistoryRepository.class, useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
                classes = {SchemaHistoryRepository.class, SchemaPlacementRepository.class, SessionClockRepository.class, DatabaseEncodingRepository.class,
                        MigrationDataCheckRepository.class, ProjectVersionIdRepair.class, CriterionVersionLinkRepository.class,
                        IdAllocator.class, SqlBuilder.class}))
public class LedgerSchemaConfiguration {
}
