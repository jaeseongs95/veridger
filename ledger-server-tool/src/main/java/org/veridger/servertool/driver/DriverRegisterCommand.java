// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.driver;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.veridger.application.admin.DriverAuditService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.database.driver.DriverRegistrar;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.DriverRegistrationFile;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliActor;
import org.veridger.servertool.database.SchemaReadiness;

/**
 * {@code driver-register --jar=<path> --class=<class>}: registers the JDBC driver the owner supplies. It is the one command
 * that needs no database (a new installation has no driver). The checks are those of the admin web driver page
 * ({@link DriverRegistrar}): the jar must be given as an absolute path inside the allowed directory
 * ({@code ledger.cli.driver.directory}) and be a readable regular file that opens as an archive, and the class must be a
 * {@code java.sql.Driver} that accepts the configured JDBC URL ({@code ledger.jdbc.url}); the owner and the permissions of
 * the jar are not checked (the allowed directory is the control); then the SHA-256 of the jar is taken and the registration file is replaced
 * atomically. A refused registration leaves the file as it was. As in the admin web, every refusal about the jar or the
 * class has the one fixed text and the specific reason goes to the log. The running products keep their pool: the new
 * driver is used after their next start.
 *
 * <p>When the ledger database can be reached and its schema is up to date the registration is also recorded in the
 * owner's audit trail as {@code cli:<process user>}; otherwise (no database yet, a schema that is not migrated or was dropped,
 * a pending upgrade) it is logged with the actor and the digest, the command says that the row is still to come, and
 * {@code migrate} and {@code setup} write it when the schema is ready ({@link PendingDriverAudit}). A database that cannot be
 * reached is DATABASE_FAILED. The file is
 * never written inside the transaction of the audit row ({@link DriverRegistrationFile#register}): the checks and the new
 * file come first, outside any transaction, the audit row is committed, and the old file is replaced after the commit. A
 * transaction that does not commit leaves the file as it was (DATABASE_FAILED); a replacement that fails after the commit
 * is DRIVER_FILE_FAILED, and the committed row documents the attempt. The option values are written {@code --name=value}
 * (see {@link CliOptions}); the option {@code class} names the driver class, it is no Spring property.
 */
@Component
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class DriverRegisterCommand implements LedgerCommand {

    static final String JAR = "jar";
    static final String CLASS = "class";

    // a command is made for every command line: what reads and checks settings is asked for when this one runs
    private final ObjectProvider<DriverRegistrar> registrar;
    private final ObjectProvider<DriverRegistrationFile> registrationFile;
    private final Clock clock;
    private final CliActor actor;
    private final ObjectProvider<DriverAuditService> audit;
    private final ObjectProvider<SchemaVerifier> schema;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.DRIVER_REGISTER;
    }

    @Override
    public Set<String> options() {
        return Set.of(JAR, CLASS);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String jar = CliOptions.required(context, JAR);
        String className = CliOptions.required(context, CLASS);
        OwnerIdentity owner = actor.current();
        CheckedDriver driver;
        try {
            driver = CheckedDriver.of(registrar.getObject().check(jar, className, clock.instant()));
        } catch (InfrastructureException refused) {
            throw new FailureException(ServerErrorCode.DRIVER_INVALID, refused, refused.args().getFirst());
        }
        DriverRegistrationFile file = registrationFile.getObject();
        boolean rowWritten;
        try {
            rowWritten = register(file, driver, owner);
        } catch (InfrastructureException failure) {
            throw new FailureException(ServerErrorCode.DRIVER_FILE_FAILED, failure, file.path().toString());
        } catch (DataAccessException | TransactionException failure) {
            throw new FailureException(ServerErrorCode.DATABASE_FAILED, failure);
        }
        output.info(messages.get("driver-register.registered", driver.className(), driver.jar(), driver.sha256(),
                file.path().toString()));
        if (!rowWritten) {
            output.info(messages.get("driver-register.pending"));
        }
    }

    /**
     * The audit row and the file, in the order of {@link DriverRegistrationFile#register}; this runs in no transaction (the
     * audit row is a method of {@link DriverAuditService}, which opens and commits its own). Without a database, or while the schema of the database is not up to date (not migrated, dropped,
     * an upgrade pending: the audit table is not there or is not the one of this version), there is no row to write yet: a log
     * line stands in for it, the file is replaced at once, and {@code migrate} and {@code setup} write the row when the schema is
     * ready ({@link PendingDriverAudit}). A database that cannot be reached is no such case: it is DATABASE_FAILED.
     *
     * @return whether the row of the audit trail was written
     */
    private boolean register(DriverRegistrationFile file, CheckedDriver driver, OwnerIdentity owner) {
        DriverAuditService writer = audit.getIfAvailable();
        DriverRegistration registration = driver.registration();
        String detail = PendingDriverAudit.detail(driver.jar(), driver.sha256());
        if (writer == null) {
            file.register(registration, () -> LOG.info(
                    "driver registered by {}: {} {} (no ledger database is configured, so there is no row of the owner's "
                            + "audit trail; migrate or setup records it)", owner.value(), driver.className(),
                    DriverRegistrar.printable(detail)));
            return false;
        }
        SchemaVerifier verifier = schema.getIfAvailable();
        if (verifier != null) {
            try {
                verifier.verify();
            } catch (InfrastructureException notReady) {
                // only a schema that is not there yet (not migrated, dropped) or that waits for a file is the case that
                // migrate and setup repair; a database that cannot be reached is a failure, and so is a schema that is
                // broken (a changed file, a failed attempt): the refusal says which, as every other command does
                if (notReady.code() == InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE
                        || notReady.code() == InfrastructureCode.INTERNAL_ERROR) {
                    throw new FailureException(ServerErrorCode.DATABASE_FAILED, notReady);
                }
                if (notReady.code() != InfrastructureCode.SCHEMA_HISTORY_MISSING
                        && notReady.code() != InfrastructureCode.SCHEMA_PENDING) {
                    throw SchemaReadiness.refusal(notReady);
                }
                file.register(registration, () -> LOG.info(
                        "driver registered by {}: {} {} (the schema of the ledger database is not up to date, {}; migrate or "
                                + "setup records the row of the owner's audit trail)", owner.value(),
                        driver.className(), DriverRegistrar.printable(detail), notReady.code()));
                return false;
            }
        }
        file.register(registration, () -> writer.recordRegistered(owner, driver.className(), detail));
        return true;
    }

    /**
     * A driver that the registrar has accepted. A registration that is read from its file can miss any value, one that was
     * checked has the jar, the class and the digest.
     */
    private record CheckedDriver(DriverRegistration registration, String jar, String className, String sha256) {

        static CheckedDriver of(DriverRegistration checked) {
            return new CheckedDriver(checked, Objects.requireNonNull(checked.jar(), "jar").toString(),
                    Objects.requireNonNull(checked.className(), "className"),
                    Objects.requireNonNull(checked.sha256(), "sha256"));
        }
    }
}
