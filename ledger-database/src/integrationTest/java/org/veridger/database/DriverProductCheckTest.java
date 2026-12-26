// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.driver.DriverDataSources;
import org.veridger.database.support.ReportingDataSource;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.database.TestDatabase;

/**
 * SQB-008: where the pool is made ready ({@link DriverDataSources#create} calls {@code requireConfiguredProduct}), the configured
 * JDBC URL must name PostgreSQL and the connections must report it. The connections here are those of the PostgreSQL of the test
 * PC, and a connection that reports another product name (no other DBMS is needed). The pools that the driver tests make with the
 * PostgreSQL URL (DRV-006, DRV-019) are the accepting side of {@code create}.
 */
@VeridgerKind("INT")
class DriverProductCheckTest {

    private static InfrastructureCode codeOf(DataSource pool, String url) {
        return (InfrastructureCode) catchThrowableOfType(InfrastructureException.class,
                () -> DriverDataSources.requireConfiguredProduct(pool, url)).code();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0370")
    @Test
    @DisplayName("SQB-008 the URL of the product the pool connects to is accepted")
    void theUrlOfTheConnectedProductIsAccepted() {
        DataSource pool = TestDatabase.shared().pool();
        assertThatCode(() -> DriverDataSources.requireConfiguredProduct(pool, TestDatabase.shared().settings().url()))
                .doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0371")
    @Test
    @DisplayName("SQB-008 a URL of another product than PostgreSQL is refused, and a PostgreSQL URL whose connection reports another product is refused with both named")
    void aUrlOfAnotherProductIsRefused() throws Exception {
        DataSource pool = TestDatabase.shared().pool();
        for (String url : new String[] {"jdbc:mysql://localhost/db", "jdbc:mariadb://localhost/db",
                "jdbc:oracle:thin:@localhost:1521/db", "jdbc:derby:memory:x"}) {
            assertThat(codeOf(pool, url)).as(url).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);
        }
        DataSource mysql = ReportingDataSource.of("MySQL").source();
        assertThatThrownBy(() -> DriverDataSources.requireConfiguredProduct(mysql, TestDatabase.shared().settings().url()))
                .isInstanceOfSatisfying(InfrastructureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_MISMATCH);
                    assertThat(refused.args()).containsExactly("POSTGRESQL", "MySQL");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9533")
    @ParameterizedTest
    @ValueSource(ints = {9, 16, 17})
    @DisplayName("a PostgreSQL server older than version 18 is refused with its version and the version that is needed")
    void anOlderServerIsRefused(int major) throws Exception {
        DataSource older = ReportingDataSource.postgres(major).source();
        assertThatThrownBy(() -> DriverDataSources.requireConfiguredProduct(older, TestDatabase.shared().settings().url()))
                .isInstanceOfSatisfying(InfrastructureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_VERSION_TOO_OLD);
                    assertThat(refused.args()).containsExactly(major + ".4", "18");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9534")
    @ParameterizedTest
    @ValueSource(ints = {18, 19, 20})
    @DisplayName("PostgreSQL 18 and every later version is accepted")
    void theLowestSupportedVersionAndLaterOnesAreAccepted(int major) throws Exception {
        DataSource supported = ReportingDataSource.postgres(major).source();
        assertThatCode(() -> DriverDataSources.requireConfiguredProduct(supported, TestDatabase.shared().settings().url()))
                .doesNotThrowAnyException();
    }
}
