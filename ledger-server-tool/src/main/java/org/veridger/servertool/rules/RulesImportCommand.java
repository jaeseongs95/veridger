// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.rules;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.files.PathGuards;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code rules-import --set=<code> --from=<path> [--dry-run]}: parses a local Markdown file (strict UTF-8, &lt;=256 KiB,
 * NOFOLLOW check) into staged {@code ADD} work-rule drafts ({@code origin_author=NULL}) without publishing.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class RulesImportCommand implements LedgerCommand {

    static final String SET = "set";
    static final String FROM = "from";
    static final String DRY_RUN = "dry-run";

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<WorkRuleDraftService> workRuleDrafts;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.RULES_IMPORT;
    }

    @Override
    public Set<String> options() {
        return Set.of(SET, FROM, DRY_RUN);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String setCode = CliOptions.required(context, SET);
        Path fromPath = parsePath(CliOptions.required(context, FROM));
        boolean dryRun = CliOptions.flag(context, DRY_RUN);

        String markdown = readStrictUtf8NoFollow(fromPath);
        CliLedger target = DatabaseBeans.require(ledger);
        List<DraftItemView> items = target.call(
                () -> DatabaseBeans.require(workRuleDrafts).importMarkdownAsOwner(setCode, markdown, dryRun, target.actor()));
        output.info(messages.get(dryRun ? "rules-import.dry-run" : "rules-import.imported",
                setCode, Integer.toString(items.size())));
        for (DraftItemView item : items) {
            output.info(messages.get("rules-import.item", item.ruleId(), item.level().name(), item.kindCode(),
                    item.title()));
        }
    }

    private static Path parsePath(String raw) {
        try {
            return PathGuards.userPath(raw);
        } catch (InvalidPathException invalid) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, invalid);
        }
    }

    private static String readStrictUtf8NoFollow(Path path) {
        byte[] bytes;
        try {
            bytes = PathGuards.readPlainFile(path, WorkRuleDraftService.MAX_IMPORT_BYTES);
        } catch (IOException failure) {
            throw new FailureException(ServerErrorCode.RULES_FILE_INVALID, failure, path.toString());
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException invalidUtf8) {
            throw new FailureException(ServerErrorCode.RULES_FILE_INVALID, invalidUtf8, path.toString());
        }
    }
}
