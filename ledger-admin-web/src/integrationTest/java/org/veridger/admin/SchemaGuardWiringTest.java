// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.ConsoleConfiguration;
import org.veridger.admin.console.ConsoleDatabaseConfiguration;
import org.veridger.database.driver.LedgerDataSourceConfiguration;
import org.veridger.database.schema.LedgerSchemaGuardConfiguration;

/**
 * SCH-010 (the admin web): a pending (unapplied) schema file or a FAILED row stops the start of the console. The console
 * takes the database from {@code ConsoleDatabaseConfiguration}, which imports the startup guard of the database module and
 * is in the package that {@code ConsoleConfiguration} scans, so a console that has a registered driver has the guard too.
 * The guard checks the schema while its bean is made (the context never finishes starting and nothing is served); the
 * refusals themselves, and that a refused start writes nothing, are asserted on the guard in the database module
 * ({@code SchemaMigratorTest}, {@code SchemaGuardRefusalTest}).
 */
@VeridgerKind("INT")
class SchemaGuardWiringTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7864")
    @Test
    @DisplayName("SCH-010: the console's database configuration imports the schema guard next to the data source, and the console scans its package")
    void sch010_theConsoleImportsTheGuard() {
        assertThat(ConsoleDatabaseConfiguration.class.getAnnotation(Configuration.class)).isNotNull();
        Import imports = ConsoleDatabaseConfiguration.class.getAnnotation(Import.class);
        assertThat(imports).isNotNull();
        assertThat(imports.value()).containsExactlyInAnyOrder(LedgerDataSourceConfiguration.class,
                LedgerSchemaGuardConfiguration.class);

        ComponentScan scan = ConsoleConfiguration.class.getAnnotation(ComponentScan.class);
        assertThat(scan).isNotNull();
        assertThat(scan.basePackageClasses()).contains(ConsoleConfiguration.class);
        assertThat(ConsoleDatabaseConfiguration.class.getPackageName())
                .isEqualTo(ConsoleConfiguration.class.getPackageName());
    }
}
