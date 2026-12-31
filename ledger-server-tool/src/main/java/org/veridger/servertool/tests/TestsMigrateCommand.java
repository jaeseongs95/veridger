// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.tests;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TestCaseMigration;
import org.veridger.application.write.TestCaseMigration.MigrationCase;
import org.veridger.application.write.TestCaseMigration.RenumberRequest;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.NewTarget;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.migration.MigrationFiles.Cases;
import org.veridger.commandline.migration.MigrationFiles.Renumber;
import org.veridger.commandline.migration.MigrationFiles.StoredCase;
import org.veridger.commandline.migration.MigrationStep;
import org.veridger.commandline.migration.StepFiles;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-migrate export --project=<id> --out=<file>} and {@code tests-migrate renumber <file> --out=<file>}: the steps of
 * {@code tests-migrate} that work on the ledger database. Both write the same file, the test cases of the project with their earlier
 * test names, which the step {@code plan} of the client side takes. {@code renumber} asks for the new numbers while its result file
 * is open, so a file that cannot be made stops it before a number changes. The same request may be sent again: a case gets one new
 * number.
 */
@Component
@RequiredArgsConstructor
public class TestsMigrateCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<TestCaseMigration> testCaseMigration;
    // asked for when the command runs: every command line makes every command, and the JSON mapper is slow to make
    private final ObjectProvider<JsonMapper> json;
    private final ObjectProvider<StepFiles> files;
    private final CliOutput output;

    @Override
    public ServerCommand name() {
        return ServerCommand.TESTS_MIGRATE;
    }

    @Override
    public Set<String> options() {
        return MigrationStep.allOptions();
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        MigrationStep step = MigrationStep.of(operands, context);
        List<String> rest = operands.subList(1, operands.size());
        switch (step) {
            case EXPORT -> export(rest, context, call);
            case RENUMBER -> renumber(CliOptions.onlyOperand(rest), context, call);
            // the client side has these
            case PLAN, APPLY -> throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
    }

    private void export(List<String> operands, CommandContext context, CommandCall call) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String projectId = CliOptions.required(context, MigrationStep.PROJECT);
        Path target = NewTarget.checked(call, CliOptions.required(context, MigrationStep.OUT));
        CliLedger database = DatabaseBeans.require(ledger);
        writeCases(target, projectId, () -> database.call(() -> DatabaseBeans.require(testCaseMigration).migrationCases(projectId)));
    }

    private void renumber(String raw, CommandContext context, CommandCall call) {
        Path target = NewTarget.checked(call, CliOptions.required(context, MigrationStep.OUT));
        Renumber request = files.getObject().read(call, raw, Renumber.class);
        List<RenumberRequest> requests = request.cases().stream()
                .map(wanted -> new RenumberRequest(wanted.caseId(), wanted.kind())).toList();
        CliLedger database = DatabaseBeans.require(ledger);
        writeCases(target, request.projectId(), () -> database.call(() ->
                DatabaseBeans.require(testCaseMigration).renumber(request.projectId(), requests, database.actor())));
    }

    /** Asks the ledger for the cases once the new file is open, so nothing is asked of it when the file cannot be made. */
    private void writeCases(Path target, String projectId, Supplier<List<MigrationCase>> asked) {
        List<StoredCase> cases = new ArrayList<>();
        NewTarget.write(target, out -> {
            asked.get().forEach(found -> cases.add(new StoredCase(found.caseId(), found.testRef())));
            out.write(files.getObject().bytesOf(new Cases(projectId, cases)));
        });
        output.info(json.getObject().writeValueAsString(new Exported(projectId, cases.size(), target.toString())));
    }

    /** What both steps print: the project, how many test cases the file holds, and the file. */
    private record Exported(String projectId, int cases, String out) {
    }
}
