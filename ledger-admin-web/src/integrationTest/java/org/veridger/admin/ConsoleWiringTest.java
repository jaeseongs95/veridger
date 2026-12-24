// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.app.AdminBeansConfiguration;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerSourceProperties;
import org.veridger.admin.app.Ui;
import org.veridger.admin.support.AdminTest;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the console of the admin tests exists by the production path, not by a profile. The test registers
 * the PostgreSQL driver and leaves the product's DataSource configuration out of its scan, so {@code
 * DriverRegisteredCondition} (the one condition of the product) holds because the loader opens the registered jar, the mode is
 * {@code CONSOLE} because a {@code DataSource} exists, and the DataSource is the one of the test database. {@link
 * AdminMode} follows the {@code DataSource} and nothing else.
 */
@VeridgerKind("INT")
@AdminTest
class ConsoleWiringTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private AdminMode mode;

    @Autowired
    private Ui ui;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7610")
    @Test
    @DisplayName("a registered driver and the test's own DataSource: the mode is CONSOLE, the DataSource is the test one, and the DataSource configuration of the product is not in the context")
    void theConsoleExistsByTheProductionCondition() {
        assertThat(mode).isEqualTo(AdminMode.CONSOLE);
        assertThat(ui.console()).isTrue();
        assertThat(context.getBeansOfType(DataSource.class)).hasSize(1);
        assertThat(context.getBeansOfType(RegisteredDriver.class)).as("the driver of the product is not opened by the test").isEmpty();
        assertThat(ui.sourceUrl()).isEqualTo(LedgerSourceProperties.PUBLIC_REPOSITORY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9523")
    @Test
    @DisplayName("the constraints of what is stored run in the console: a session time below its minimum is refused at the repository")
    void theConstraintsRun() {
        AdminSessionRepository sessions = context.getBean(AdminSessionRepository.class);

        ValidationException refused = catchThrowableOfType(ValidationException.class,
                () -> sessions.updatePolicy(AdminSessionRepository.MIN_TTL_MINUTES - 1, null, Instant.EPOCH));

        assertThat(refused.issues()).extracting(ValidationIssue::path).containsExactly("ttlValue");
    }

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withUserConfiguration(AdminBeansConfiguration.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7611")
    @Test
    @DisplayName("AdminMode is CONSOLE with a DataSource in the context and SETUP without one")
    void theModeFollowsTheDataSource() {
        runner().withBean(DataSource.class, DriverManagerDataSource::new)
                .run(context -> assertThat(context.getBean(AdminMode.class)).isEqualTo(AdminMode.CONSOLE));
        runner().run(context -> assertThat(context.getBean(AdminMode.class)).isEqualTo(AdminMode.SETUP));
    }
}
