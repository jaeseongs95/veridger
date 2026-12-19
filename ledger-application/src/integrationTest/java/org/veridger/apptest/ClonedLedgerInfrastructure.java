// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.veridger.testplatform.database.ClonedDataSourceConfiguration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;

/**
 * The infrastructure of a service test context on a database of its own copied from the migrated template of the test platform
 * (its schema named by {@link ClonedDatabaseInitializer}, which the context names as its initializer): the copy and the data
 * source on it ({@link ClonedDataSourceConfiguration}) and the beans of {@link LedgerTestBeans}. The schema is complete before the context starts, so no migration runs.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({ClonedDataSourceConfiguration.class, LedgerTestBeans.class})
public class ClonedLedgerInfrastructure {
}
