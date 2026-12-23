// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.driver.LedgerDataSourceConfiguration;
import org.veridger.database.schema.LedgerSchemaGuardConfiguration;
import org.veridger.database.schema.SchemaGuard;
import org.veridger.mcp.config.ProductionDatabaseConfiguration;

/**
 * SCH-010 (the MCP server): a pending (unapplied) schema file or a FAILED row stops the start of the server. The server takes
 * the database from {@code ProductionDatabaseConfiguration}, which imports the startup guard; the guard checks the schema
 * while its bean is made, so the context never finishes starting and the transport (and with it {@code /healthz}) is never
 * served. The refusals themselves, and that a refused start writes nothing, are asserted on the guard in the database module
 * ({@code SchemaMigratorTest}, {@code SchemaGuardRefusalTest}); the tests of this module run on the test schema and so
 * leave the production configuration out.
 */
@VeridgerKind("UNIT")
class SchemaGuardWiringTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6584")
    @Test
    @DisplayName("SCH-010: the server's database configuration imports the schema guard next to the data source, and it is a configuration of the packages that the application scans")
    void sch010_theServerImportsTheGuard() {
        assertThat(ProductionDatabaseConfiguration.class.getAnnotation(Configuration.class)).isNotNull();
        Import imports = ProductionDatabaseConfiguration.class.getAnnotation(Import.class);
        assertThat(imports).isNotNull();
        assertThat(imports.value()).containsExactlyInAnyOrder(LedgerDataSourceConfiguration.class,
                LedgerSchemaGuardConfiguration.class);
        assertThat(ProductionDatabaseConfiguration.class.getPackageName())
                .startsWith(LedgerMcpServerApplication.class.getPackageName() + ".");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6585")
    @Test
    @DisplayName("SCH-010: the guard is made with the context, not after it: a schema that is not up to date fails the creation of its bean, so no web server of the application is started")
    void sch010_theGuardFailsTheContextWhileItIsStarting() {
        Import imports = LedgerSchemaGuardConfiguration.class.getAnnotation(Import.class);
        assertThat(imports.value()).contains(SchemaGuard.class);
        assertThat(InitializingBean.class).isAssignableFrom(SchemaGuard.class);
    }
}
