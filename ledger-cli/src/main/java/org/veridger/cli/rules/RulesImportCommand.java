// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.rules;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.files.PathGuards;

/**
 * {@code rules-import --set=<code> --from=<path> [--dry-run]}: parses a local Markdown file (strict UTF-8, &lt;=256 KiB,
 * NOFOLLOW check) into staged {@code ADD} work-rule drafts ({@code origin_author=NULL}) without publishing.
 */
@Component
public class RulesImportCommand implements Command {

    static final String SET = "set";
    static final String FROM = "from";
    static final String DRY_RUN = "dry-run";

    /** Hard byte cap for untrusted Markdown import input (256 KiB). */
    public static final int MAX_IMPORT_BYTES = 256 * 1024;

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    RulesImportCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.RULES_IMPORT;
    }

    @Override
    public Set<String> options() {
        return Set.of(SET, FROM, DRY_RUN);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String setCode = CliOptions.required(arguments, SET);
        Path fromPath = parsePath(CliOptions.required(arguments, FROM));
        boolean dryRun = CliOptions.flag(arguments, DRY_RUN);

        String markdown = readStrictUtf8NoFollow(fromPath);
        CliLedger target = DatabaseBeans.require(ledger);
        List<DraftItemView> items = target.call(
                () -> target.workRuleDrafts().importMarkdownAsOwner(setCode, markdown, dryRun, target.actor()));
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
            PathGuards.requireNoLinkAncestors(path);
            BasicFileAttributes attrs = PathGuards.requireNotLink(path);
            if (!attrs.isRegularFile() || attrs.size() > MAX_IMPORT_BYTES) {
                throw new FailureException(ErrorCode.RULES_FILE_INVALID, path.toString());
            }
            try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > MAX_IMPORT_BYTES) {
                        throw new FailureException(ErrorCode.RULES_FILE_INVALID, path.toString());
                    }
                    out.write(buf, 0, n);
                }
                bytes = out.toByteArray();
            }
        } catch (IOException failure) {
            throw new FailureException(ErrorCode.RULES_FILE_INVALID, failure, path.toString());
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException invalidUtf8) {
            throw new FailureException(ErrorCode.RULES_FILE_INVALID, invalidUtf8, path.toString());
        }
    }
}
