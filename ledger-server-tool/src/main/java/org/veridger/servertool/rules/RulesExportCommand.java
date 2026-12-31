// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.rules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleModels.ExportComparison;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.OperatorStepException;
import org.veridger.commandline.UsageException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.workrule.ExportLanguage;
import org.veridger.domain.workrule.WorkRuleMarkdown;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code rules-export --project=<id> --out=<path> [--check] [--lang=<ko|en>] [--force]}: exports a project's
 * effective published work rules as deterministic UTF-8 Markdown (byte-identical to MCP
 * {@code ledger_rules(format=markdown)}), or checks an existing exported file against the current head (exit 0 when
 * byte-identical, exit 3 {@code OPERATOR_STEP} with first differing line when missing or drifted).
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class RulesExportCommand implements LedgerCommand {

    static final String PROJECT = "project";
    static final String OUT = "out";
    static final String CHECK = "check";
    static final String LANG = "lang";
    static final String FORCE = "force";

    private static final int MAX_EXISTING_READ_BYTES = 2 * 1024 * 1024;

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<WorkRuleReadService> workRuleRead;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.RULES_EXPORT;
    }

    @Override
    public Set<String> options() {
        return Set.of(PROJECT, OUT, CHECK, LANG, FORCE);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String projectId = CliOptions.required(context, PROJECT);
        Path outPath = parsePath(CliOptions.required(context, OUT));
        boolean check = CliOptions.flag(context, CHECK);
        boolean force = CliOptions.flag(context, FORCE);
        String langOption = CliOptions.valueOrNull(context, LANG);
        String requestedLang = parseLangOption(langOption);

        CliLedger target = DatabaseBeans.require(ledger);
        if (check) {
            runCheck(target, projectId, outPath, requestedLang);
            return;
        }
        runExport(target, projectId, outPath, requestedLang, force);
    }

    private void runCheck(CliLedger target, String projectId, Path outPath, String fallbackLang) {
        Optional<BasicFileAttributes> attrs = readTargetMeta(outPath);
        if (attrs.isEmpty()) {
            throw new OperatorStepException(ServerErrorCode.RULES_EXPORT_DRIFT, outPath.toString(),
                    ErrorPhrase.EXPORT_MISSING.text());
        }
        if (!attrs.orElseThrow().isRegularFile()) {
            throw new FailureException(ServerErrorCode.RULES_FILE_INVALID, outPath.toString());
        }
        byte[] actual = readNoFollow(outPath);
        ExportComparison compared = target.call(
                () -> DatabaseBeans.require(workRuleRead).compareExport(projectId, actual, fallbackLang));
        if (!compared.matches()) {
            throw new OperatorStepException(ServerErrorCode.RULES_EXPORT_DRIFT, outPath.toString(),
                    Integer.toString(compared.firstDifferentLine()));
        }
        output.info(messages.get("rules-export.check-ok", projectId, outPath.toString(), compared.lang()));
    }

    private void runExport(CliLedger target, String projectId, Path outPath, String lang, boolean force) {
        Path absolute = outPath.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent == null) {
            throw new FailureException(ServerErrorCode.PARENT_MISSING, absolute.toString());
        }
        checkAncestorsAndParent(absolute, parent);
        Optional<BasicFileAttributes> existing = readTargetMeta(absolute);
        if (existing.isPresent()) {
            if (!existing.orElseThrow().isRegularFile()) {
                throw new FailureException(ServerErrorCode.RULES_FILE_INVALID, outPath.toString());
            }
            if (!force) {
                byte[] current = readNoFollow(absolute);
                if (!WorkRuleMarkdown.hasHeader(current)) {
                    throw new FailureException(ServerErrorCode.RULES_EXPORT_FOREIGN_FILE, outPath.toString());
                }
            }
        }
        byte[] bytes = target.call(() -> DatabaseBeans.require(workRuleRead).renderMarkdown(projectId, lang))
                .getBytes(StandardCharsets.UTF_8);
        writeAtomically(parent, absolute, bytes);
        output.info(messages.get("rules-export.written", projectId, outPath.toString(), lang,
                Integer.toString(bytes.length)));
    }

    private static Path parsePath(String raw) {
        try {
            return PathGuards.userPath(raw);
        } catch (InvalidPathException invalid) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, invalid);
        }
    }

    private static String parseLangOption(@Nullable String raw) {
        try {
            return ExportLanguage.parseOrDefault("lang", raw).token();
        } catch (ValidationException unknown) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, unknown);
        }
    }

    private static void checkAncestorsAndParent(Path absolute, Path parent) {
        try {
            PathGuards.requireNoLinkAncestors(absolute);
            Optional<BasicFileAttributes> parentAttrs = PathGuards.readPlainIfPresent(parent);
            if (parentAttrs.isEmpty() || !parentAttrs.orElseThrow().isDirectory()) {
                throw new FailureException(ServerErrorCode.PARENT_MISSING, parent.toString());
            }
        } catch (IOException linkOrIo) {
            throw new FailureException(ServerErrorCode.RULES_FILE_INVALID, linkOrIo, absolute.toString());
        }
    }

    private static Optional<BasicFileAttributes> readTargetMeta(Path path) {
        try {
            PathGuards.requireNoLinkAncestors(path);
            return PathGuards.readPlainIfPresent(path);
        } catch (IOException linkOrIo) {
            throw new FailureException(ServerErrorCode.RULES_FILE_INVALID, linkOrIo, path.toString());
        }
    }

    private static byte[] readNoFollow(Path path) {
        try {
            return PathGuards.readPlainFile(path, MAX_EXISTING_READ_BYTES);
        } catch (IOException failure) {
            throw new FailureException(ServerErrorCode.RULES_FILE_INVALID, failure, path.toString());
        }
    }

    private static void writeAtomically(Path parent, Path target, byte[] bytes) {
        try (PinnedDirectory folder = PinnedDirectory.open(parent)) {
            folder.writeAtomic(target.getFileName().toString(), bytes);
        } catch (IOException failure) {
            throw new FailureException(ServerErrorCode.RULES_FILE_WRITE_FAILED, failure, target.toString(),
                    failure.getMessage() == null ? "I/O error" : failure.getMessage());
        }
    }
}
