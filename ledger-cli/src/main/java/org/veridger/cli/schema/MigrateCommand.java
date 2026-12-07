// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.schema;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.veridger.cli.CliCommand;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.database.repository.CriterionVersionLinkRepository.Decision;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * {@code migrate}: applies the pending schema files {@code V{n}__*.sql} of the database module with its migrator (the history
 * table {@code schema_history} records every attempt) and prints the versions applied; on a database that is up to date it
 * applies nothing. The server applications only verify the schema and never change it, so this is the one command (with
 * {@code setup}, which runs the same path, see {@link SchemaMigration}) that does.
 *
 * <p>{@code --owner-account=<account>} runs it as that database account (the DDL account, the one that may do DDL and
 * grant; its password is typed with hidden input and kept in memory for this run only, see
 * {@code OwnerAccountPropertySource}); the command itself only checks that the option has a value.
 * {@code --app-account=<account>} applies the grant template of the application account ({@code GrantApplier}) after the
 * schema, also when no file was pending, so that a table added by an upgrade is granted. The accounts are created
 * beforehand with the tools of the DBMS: creating an account is not ANSI SQL and not part of the product.
 *
 * <p>{@code --criterion-version-links=discard|keep} is the operator's decision on the links of 12.x release criteria to a version
 * other than their own milestone, which the upgrade to milestones cannot carry: without it the upgrade stops on them
 * ({@code SCHEMA_DATA_CONFLICT}), {@code discard} removes them and records each removal in the history of its criterion, and
 * {@code keep} records each of them there for a later restore. It is checked before anything is changed.
 */
@Component
public class MigrateCommand implements Command {

    /** The options of {@code migrate}: those of every command that migrates, and the decision on criterion version links. */
    static final Set<String> OPTIONS = Stream.concat(SchemaMigration.OPTIONS.stream(),
            Stream.of(SchemaMigration.CRITERION_VERSION_LINKS)).collect(Collectors.toUnmodifiableSet());

    private final SchemaMigration migration;

    MigrateCommand(SchemaMigration migration) {
        this.migration = migration;
    }

    @Override
    public CliCommand name() {
        return CliCommand.MIGRATE;
    }

    @Override
    public Set<String> options() {
        return OPTIONS;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Optional<String> appAccount = migration.appAccount(arguments);
        Decision criterionVersionLinks = SchemaMigration.criterionVersionLinks(arguments);
        migration.migrate(criterionVersionLinks);
        appAccount.ifPresent(migration::grant);
    }
}
