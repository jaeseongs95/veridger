// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.schema;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.veridger.application.admin.MilestoneNameRepairService;
import org.veridger.application.admin.MilestoneOrderBackfill;
import org.veridger.application.admin.TestCaseV17Backfill;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliActor;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.cli.database.LedgerRefusals;
import org.veridger.cli.driver.PendingDriverAudit;
import org.veridger.database.driver.DriverRegistrar;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.UtcSessionCheck;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

/**
 * The migration of the schema that {@code migrate} and {@code setup} share: the options of the commands (the DDL account of the
 * run, the password on standard input, the application account that gets the grants) read and checked in one place, and the
 * migration itself, the schema files {@code V{n}__*.sql} with the history table {@code schema_history}, followed by the grant
 * template of the application account when one is given. It is the one path that changes the schema; the server applications
 * only verify it. It does not check the schema first (a database that is not up to date is what it is for). Once the schema is
 * ready it also gives every milestone a name the name rule can address ({@link MilestoneNameRepairService}): names carried over
 * by the upgrade that unified project versions and milestones may not be, and each rename is printed and audited. Then it
 * numbers the milestones that have no place in the order of their project yet ({@link MilestoneOrderBackfill}): the upgrade
 * that gave milestones an order leaves them a temporary one, and each numbered project is printed.
 */
@Component
public class SchemaMigration {

    /** Read by {@code OwnerAccountEnvironmentPostProcessor}: the run connects as this account, its password is typed. */
    static final String OWNER_ACCOUNT = "owner-account";
    /** Read by {@code OwnerAccountEnvironmentPostProcessor}: the password of the owner account is the next line of standard input. */
    static final String STDIN = "stdin";
    /** The application account (one, shared by the MCP server, the admin web and the owner commands) that gets the grants. */
    static final String APP_ACCOUNT = "app-account";

    /** The options of the commands that migrate. */
    public static final Set<String> OPTIONS = Set.of(OWNER_ACCOUNT, APP_ACCOUNT, STDIN);

    private final ObjectProvider<SchemaMigrator> migrator;
    private final ObjectProvider<GrantApplier> grants;
    private final ObjectProvider<PendingDriverAudit> pendingDriver;
    private final ObjectProvider<MilestoneNameRepairService> milestoneNames;
    private final ObjectProvider<MilestoneOrderBackfill> milestoneOrder;
    private final ObjectProvider<TestCaseV17Backfill> testCasesV17;
    private final CliActor actor;
    private final LedgerRefusals refusals;
    private final CliOutput output;
    private final CliMessages messages;

    SchemaMigration(ObjectProvider<SchemaMigrator> migrator, ObjectProvider<GrantApplier> grants,
            ObjectProvider<PendingDriverAudit> pendingDriver, ObjectProvider<MilestoneNameRepairService> milestoneNames,
            ObjectProvider<MilestoneOrderBackfill> milestoneOrder, ObjectProvider<TestCaseV17Backfill> testCasesV17,
            CliActor actor, LedgerRefusals refusals, CliOutput output, CliMessages messages) {
        this.migrator = migrator;
        this.grants = grants;
        this.pendingDriver = pendingDriver;
        this.milestoneNames = milestoneNames;
        this.milestoneOrder = milestoneOrder;
        this.testCasesV17 = testCasesV17;
        this.actor = actor;
        this.refusals = refusals;
        this.output = output;
        this.messages = messages;
    }

    /**
     * Checks the options of the command and returns the application account that gets the grants, if one is given. Nothing is
     * changed here.
     *
     * @throws UsageException for an option without a value, {@code --stdin} without an owner account, or an application
     *         account that is not a plain account name
     */
    public Optional<String> appAccount(ApplicationArguments arguments) {
        // a value without a name of its own would be a blank account: refused here, before anything is changed
        Optional<String> ownerAccount = CliOptions.value(arguments, OWNER_ACCOUNT);
        // --stdin gives the password of the DDL account (the next line of standard input): with no such account it has no use
        if (CliOptions.flag(arguments, STDIN) && ownerAccount.isEmpty()) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        // a plain account name only: no SQL is made from anything else
        return CliOptions.value(arguments, APP_ACCOUNT).map(account -> {
            if (!GrantApplier.isAccountName(account)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            return account;
        });
    }

    /**
     * Applies the pending schema files and prints the versions applied (nothing when the schema is up to date). The caller
     * grants the application account next ({@link #grant}), also when no file was pending: an upgrade that adds a table has to
     * grant it, and granting again changes nothing.
     */
    public void migrate() {
        SchemaMigrator target = DatabaseBeans.require(migrator);
        List<Integer> applied;
        try {
            // the history is written in UTC, so the JVM zone is checked like in every other command
            UtcSessionCheck.verifyJvmZone();
            applied = target.migrate();
        } catch (InfrastructureException failed) {
            if (failed.code() == InfrastructureCode.SCHEMA_UPGRADE_PATH) {
                // nothing was changed: the operator is told the release to upgrade to first, step by step
                throw new FailureException(ErrorCode.UPGRADE_PATH_REFUSED, failed, failed.args().toArray(String[]::new));
            }
            throw new FailureException(ErrorCode.MIGRATION_FAILED, failed, failed.getMessage());
        } catch (DataAccessException failure) {
            throw new FailureException(ErrorCode.DATABASE_FAILED, failure);
        }
        if (applied.isEmpty()) {
            output.info(messages.get("migrate.current"));
        } else {
            output.info(messages.get("migrate.applied", String.valueOf(applied.size()),
                    applied.stream().map(version -> "V" + version).collect(Collectors.joining(", "))));
        }
        recordPendingDriver();
        repairMilestoneNames();
        numberMilestones();
        renumberTestCasesV17();
    }

    /**
     * The schema is ready now: a milestone whose name the name rule cannot address (carried over by the upgrade that unified
     * project versions and milestones) gets one it can, and each rename is printed. A schema that has been through it changes
     * nothing. A refusal of the ledger on the way (a project gone or changing under the run) ends the command as every
     * refusal of the ledger does (LEDGER_REFUSED with its code), a database failure as DATABASE_FAILED; both leave the names
     * as they were, the repair being one transaction.
     */
    private void repairMilestoneNames() {
        MilestoneNameRepairService repair = milestoneNames.getIfAvailable();
        if (repair == null) {
            return;
        }
        try {
            for (MilestoneNameRepairService.Renamed renamed : repair.repair(actor.current())) {
                // the names come from the data: a control character is shown as ? so that it cannot steer the terminal
                output.info(messages.get("migrate.milestone-renamed", renamed.projectId(),
                        DriverRegistrar.printable(renamed.milestoneId()), DriverRegistrar.printable(renamed.oldName()),
                        DriverRegistrar.printable(renamed.newName())));
            }
        } catch (LedgerException refused) {
            throw refusals.translate(refused, LedgerRefusals.Context.GENERIC);
        } catch (DataAccessException | TransactionException failure) {
            throw new FailureException(ErrorCode.DATABASE_FAILED, failure);
        }
    }

    /**
     * The schema is ready now: a driver that {@code driver-register} registered while it was not (the audit table was not there)
     * gets its row of the owner's audit trail. A registration whose row is there is left alone, so this changes nothing on a
     * schema that has been through it.
     */
    private void recordPendingDriver() {
        PendingDriverAudit pending = pendingDriver.getIfAvailable();
        if (pending == null) {
            return;
        }
        try {
            pending.recordIfMissing().ifPresent(driver -> output.info(messages.get("migrate.driver-audited", driver)));
        } catch (DataAccessException | TransactionException failure) {
            throw new FailureException(ErrorCode.DATABASE_FAILED, failure);
        }
    }

    /** The ANSI grants of the application account on the tables of the schema; granting again changes nothing. */
    public void grant(String appAccount) {
        GrantApplier applier = DatabaseBeans.require(grants);
        try {
            applier.apply(appAccount);
        } catch (InfrastructureException failed) {
            throw new FailureException(ErrorCode.GRANT_FAILED, failed);
        }
        output.info(messages.get("migrate.granted", appAccount));
    }

    /**
     * The milestones that have no place in the order of their project yet (zero or below, left by the upgrade that gave
     * milestones an order) are numbered 1..n per project in the order they were made, each project in a transaction of its
     * own, and each numbered project is printed. A run that stopped part way is completed by the next one; a schema that has
     * been through it changes nothing. Failures end the command as in {@link #repairMilestoneNames()}.
     */
    private void numberMilestones() {
        MilestoneOrderBackfill backfill = milestoneOrder.getIfAvailable();
        if (backfill == null) {
            return;
        }
        try {
            for (MilestoneOrderBackfill.Numbered numbered : backfill.backfill()) {
                output.info(messages.get("migrate.milestones-ordered", numbered.projectId(),
                        String.valueOf(numbered.milestones()), String.valueOf(numbered.byRecord()),
                        String.valueOf(numbered.byName())));
            }
        } catch (LedgerException refused) {
            throw refusals.translate(refused, LedgerRefusals.Context.GENERIC);
        } catch (DataAccessException | TransactionException failure) {
            throw new FailureException(ErrorCode.DATABASE_FAILED, failure);
        }
    }

    /**
     * Stage 2 of the v17 test-case upgrade: renumbers pre-v17 6-digit test case ids to
     * {@code <PROJECT_CODE>-TC-<KIND_CODE>-<NNNN>} one project transaction at a time. Idempotent; no-op on fresh or
     * already-migrated databases.
     */
    private void renumberTestCasesV17() {
        TestCaseV17Backfill backfill = testCasesV17.getIfAvailable();
        if (backfill == null) {
            return;
        }
        try {
            for (TestCaseV17Backfill.Renumbered done : backfill.backfill()) {
                output.info(messages.get("migrate.test-cases-backfilled", done.projectId(),
                        done.projectCode(), String.valueOf(done.cases())));
            }
        } catch (LedgerException refused) {
            throw refusals.translate(refused, LedgerRefusals.Context.GENERIC);
        } catch (DataAccessException | TransactionException failure) {
            throw new FailureException(ErrorCode.DATABASE_FAILED, failure);
        }
    }
}
