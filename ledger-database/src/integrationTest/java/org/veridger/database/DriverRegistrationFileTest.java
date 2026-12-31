// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.database.driver.RegistrationYaml;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.DriverRegistrationFile;
import org.veridger.database.driver.DriverRegistrationFile.Location;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * DRV-040 to DRV-045 (F3, principle 4.4): the registration file is replaced after the audit row has committed, never
 * inside its transaction. The audit row is a call here: it opens its own transaction and has committed when it returns, so a row
 * that is refused and a commit that fails are both a call that throws. No database here.
 */
@VeridgerKind("INT")
class DriverRegistrationFileTest {

    private static final DriverRegistration OLD = new DriverRegistration(Path.of("/drivers/old.jar"), "org.old.Driver",
            "a".repeat(64), Instant.parse("2026-11-05T10:00:00Z"));
    private static final DriverRegistration NEW = new DriverRegistration(Path.of("/drivers/new.jar"), "org.new.Driver",
            "b".repeat(64), Instant.parse("2026-11-06T10:00:00Z"));

    @TempDir
    Path directory;

    /** The registration file as a container assembles it, at this path. */
    private static DriverRegistrationFile registrationAt(Path file) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(Location.class, () -> new Location(file));
            context.register(RegistrationYaml.class, DriverRegistrationFile.class);
            context.refresh();
            return context.getBean(DriverRegistrationFile.class);
        }
    }

    /** A file with the old registration in it, in a directory that does not exist yet. */
    private DriverRegistrationFile fileWithTheOldRegistration() {
        DriverRegistrationFile file = registrationAt(directory.resolve("conf/jdbc-driver.yaml"));
        file.write(OLD);
        return file;
    }

    private static List<String> namesIn(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0271")
    @Test
    @DisplayName("DRV-041 / DRV-042 an audit row that cannot be written or committed leaves the file as it was and removes the temporary file; the failure reaches the caller")
    void aFailedAuditRowLeavesTheFile() throws IOException {
        DriverRegistrationFile file = fileWithTheOldRegistration();

        assertThatThrownBy(() -> file.register(NEW, () -> {
            throw new IllegalStateException("the audit row is refused");
        })).isInstanceOf(IllegalStateException.class).hasMessage("the audit row is refused");

        assertThat(file.read().orElseThrow().sha256()).isEqualTo(OLD.sha256());
        assertThat(namesIn(file.path().getParent())).containsExactly("jdbc-driver.yaml");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0274")
    @Test
    @DisplayName("DRV-043 a move that fails after the audit row is logged at ERROR and thrown, and no temporary file is left")
    void aFailedMoveIsNotSwallowed() throws IOException {
        // the target is a directory that is not empty: no file system moves a file over it
        Path target = Files.createDirectories(directory.resolve("not-a-file/inside"));
        Path blocked = target.getParent();
        DriverRegistrationFile file = registrationAt(blocked);
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory
                .getLogger(DriverRegistrationFile.class);
        logger.addAppender(log);
        AtomicInteger auditRows = new AtomicInteger();
        try {
            assertThatThrownBy(() -> file.register(NEW, auditRows::incrementAndGet))
                    .isInstanceOfSatisfying(InfrastructureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(InfrastructureCode.INTERNAL_ERROR);
                        assertThat(failure.getCause()).isInstanceOf(IOException.class);
                    });
        } finally {
            logger.detachAppender(log);
        }

        assertThat(log.list).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getThrowableProxy()).isNotNull();
        });
        assertThat(auditRows).as("the audit row is written first and records the attempt").hasValue(1);
        assertThat(Files.isDirectory(blocked)).isTrue();
        assertThat(namesIn(directory)).as("no temporary file next to the target").containsExactly("not-a-file");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0275")
    @Test
    @DisplayName("DRV-044 register is called outside any transaction (the audit row opens its own): called inside one it refuses, because the new file would be written inside it")
    void itIsRefusedInsideATransaction() throws IOException {
        DriverRegistrationFile file = fileWithTheOldRegistration();

        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> file.register(NEW, () -> { })).isInstanceOf(IllegalStateException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }

        assertThat(file.read().orElseThrow().sha256()).isEqualTo(OLD.sha256());
        assertThat(namesIn(file.path().getParent())).containsExactly("jdbc-driver.yaml");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0272")
    @Test
    @DisplayName("DRV-040 / DRV-045 the file is replaced after the audit row: while the row is written the old file is still there, afterwards the new one with every value, and no temporary file stays")
    void theFileIsReplacedAfterTheAuditRow() throws IOException {
        DriverRegistrationFile file = fileWithTheOldRegistration();
        List<String> order = new ArrayList<>();

        file.register(NEW, () -> order.add(file.read().orElseThrow().sha256()));

        assertThat(order).containsExactly(OLD.sha256());
        assertThat(file.read().orElseThrow()).isEqualTo(new DriverRegistrationFile.Entry(
                Objects.requireNonNull(NEW.jar(), "NEW.jar").toString(),
                Objects.requireNonNull(NEW.className(), "NEW.className"),
                Objects.requireNonNull(NEW.sha256(), "NEW.sha256"),
                Objects.requireNonNull(NEW.registeredAt(), "NEW.registeredAt")));
        assertThat(namesIn(file.path().getParent())).containsExactly("jdbc-driver.yaml");
    }
}
