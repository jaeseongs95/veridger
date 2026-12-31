// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.setup;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.OperatorStepException;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.UsageException;
import org.veridger.database.schema.ApplicationAccountAccess;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.seed.SeedCode;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;
import org.veridger.servertool.schema.SchemaMigration;

/**
 * {@code setup [--owner-account=<account>] [--app-account=<account>] [--stdin]}: the first setup of the ledger database, and
 * what an operator runs after every upgrade as well. In this order:
 *
 * <ol>
 * <li>the migration of the schema, the path of {@code migrate} with its three options ({@link SchemaMigration}: the schema
 * files and the history, the grants of the application account);</li>
 * <li>the check that the application account can use the schema ({@link ApplicationAccountAccess}). Running {@code setup} or
 * {@code migrate} with {@code --app-account} grants usage on the schema together with the table rights; when it is still
 * missing (for example when {@code --app-account} was omitted) the command ends with exit code 3
 * ({@link OperatorStepException}) before anything is added;</li>
 * <li>the codes of the seed bundle ({@link PackagedSeed}) that the ledger does not have, added through the service of
 * {@code code-set} and of the admin web, so the code revision and the owner's audit trail ({@code cli:<process user>}) are kept;
 * a code that exists is never changed (a code the owner changed or retired stays as he left it). All of them are one call of
 * the service, so one transaction: a seed that fails half way adds nothing;</li>
 * <li>the comparison of the seed with the database by counts and by digest ({@link SeedReport});</li>
 * <li>the first key of the attachments, when the attachments are configured and no key is active yet
 * ({@link AttachmentKeySetup}: the key file, and its id as {@code ledger.attachments.active-key-id} in {@code local.yaml}).</li>
 * </ol>
 *
 * Every step can be repeated: a run that stopped at the grants or at the check (or whose seed failed, which leaves no code
 * behind) is finished by the next one, and a run on a complete installation changes nothing and prints the same report.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class SetupCommand implements LedgerCommand {

    private final SchemaMigration migration;
    private final PackagedSeed seed;
    private final ObjectProvider<ApplicationAccountAccess> applicationAccount;
    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<CommonCodeService> codes;
    private final AttachmentKeySetup attachmentKey;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.SETUP;
    }

    @Override
    public Set<String> options() {
        return SchemaMigration.OPTIONS;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Optional<String> appAccount = migration.appAccount(context);
        // a seed that cannot be read is found before the database is touched
        List<SeedCode> wanted = seed.codes();
        migration.migrate();
        appAccount.ifPresent(migration::grant);
        requireApplicationAccount();
        CliLedger target = DatabaseBeans.require(ledger);
        List<CodeCommand> commands = wanted.stream().map(code -> new CodeCommand(code.group().name(), code.code(),
                code.nameKo(), code.nameEn(), code.descriptionKo(), code.descriptionEn(), code.sortOrder(), code.state().name())).toList();
        // one use case, one service method, one transaction: a seed that fails half way leaves no part of it behind
        int added = target.call(() -> DatabaseBeans.require(codes).seed(commands, target.actor()));
        output.info(messages.get("setup.seeded", String.valueOf(added)));
        SeedReport report = SeedReport.compare(wanted, current(target, wanted));
        output.info(messages.get("setup.report", String.valueOf(report.seed()), String.valueOf(report.present()),
                String.valueOf(report.same()), String.valueOf(report.changed()), report.seedDigest(),
                report.databaseDigest()));
        attachmentKey.ensure(target);
    }

    /** The check of the second step; the schema is migrated and nothing else has been done when it stops here. */
    private void requireApplicationAccount() {
        ApplicationAccountAccess access = DatabaseBeans.require(applicationAccount);
        if (!access.canUseSchema()) {
            throw new OperatorStepException(ServerErrorCode.APP_ACCOUNT_NO_ACCESS, access.account());
        }
    }

    /** The codes of the database in the groups the seed names. */
    private List<SeedCode> current(CliLedger target, List<SeedCode> wanted) {
        List<SeedCode> database = new ArrayList<>();
        for (CodeGroup group : wanted.stream().map(SeedCode::group).distinct().toList()) {
            for (CommonCode code : target.call(() -> DatabaseBeans.require(codes).list(group))) {
                database.add(SeedReport.of(code));
            }
        }
        return database;
    }
}
