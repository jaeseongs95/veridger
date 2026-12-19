// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.rules;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.OperatorStepException;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.domain.workrule.WorkRuleMarkdown;
import org.veridger.files.PathGuards;

/**
 * {@code rules-export --project=<id> --out=<path> [--check] [--lang=<ko|en>] [--force]}: exports a project's
 * effective published work rules as deterministic UTF-8 Markdown (byte-identical to MCP
 * {@code ledger_rules(format=markdown)}), or checks an existing exported file against the current head (exit 0 when
 * byte-identical, exit 3 {@code OPERATOR_STEP} with first differing line when missing or drifted).
 */
@Component
public class RulesExportCommand implements Command {

    static final String PROJECT = "project";
    static final String OUT = "out";
    static final String CHECK = "check";
    static final String LANG = "lang";
    static final String FORCE = "force";

    private static final int MAX_EXISTING_READ_BYTES = 2 * 1024 * 1024;

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    RulesExportCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.RULES_EXPORT;
    }

    @Override
    public Set<String> options() {
        return Set.of(PROJECT, OUT, CHECK, LANG, FORCE);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String projectId = CliOptions.required(arguments, PROJECT);
        Path outPath = parsePath(CliOptions.required(arguments, OUT));
        boolean check = CliOptions.flag(arguments, CHECK);
        boolean force = CliOptions.flag(arguments, FORCE);
        String langOption = CliOptions.valueOrNull(arguments, LANG);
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
            throw new OperatorStepException(ErrorCode.RULES_EXPORT_DRIFT, outPath.toString(), "missing");
        }
        if (!attrs.orElseThrow().isRegularFile()) {
            throw new FailureException(ErrorCode.RULES_FILE_INVALID, outPath.toString());
        }
        byte[] actual = readNoFollow(outPath);
        String effectiveLang = WorkRuleMarkdown.headerLang(actual).orElse(fallbackLang);
        byte[] expected = target.call(() -> target.workRuleRead().renderMarkdown(projectId, effectiveLang))
                .getBytes(StandardCharsets.UTF_8);
        int diffLine = WorkRuleMarkdown.firstDiffLine(expected, actual);
        if (diffLine != 0) {
            throw new OperatorStepException(ErrorCode.RULES_EXPORT_DRIFT, outPath.toString(),
                    Integer.toString(diffLine));
        }
        output.info(messages.get("rules-export.check-ok", projectId, outPath.toString(), effectiveLang));
    }

    private void runExport(CliLedger target, String projectId, Path outPath, String lang, boolean force) {
        Path absolute = outPath.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent == null) {
            throw new FailureException(ErrorCode.PARENT_MISSING, absolute.toString());
        }
        checkAncestorsAndParent(absolute, parent);
        Optional<BasicFileAttributes> existing = readTargetMeta(absolute);
        if (existing.isPresent()) {
            if (!existing.orElseThrow().isRegularFile()) {
                throw new FailureException(ErrorCode.RULES_FILE_INVALID, outPath.toString());
            }
            if (!force) {
                byte[] current = readNoFollow(absolute);
                if (!WorkRuleMarkdown.hasHeader(current)) {
                    throw new FailureException(ErrorCode.RULES_EXPORT_FOREIGN_FILE, outPath.toString());
                }
            }
        }
        byte[] bytes = target.call(() -> target.workRuleRead().renderMarkdown(projectId, lang))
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

    private static String parseLangOption(String raw) {
        if (raw == null) {
            return WorkRuleMarkdown.LANG_EN;
        }
        String trimmed = raw.strip();
        if (WorkRuleMarkdown.LANG_EN.equals(trimmed) || WorkRuleMarkdown.LANG_KO.equals(trimmed)) {
            return trimmed;
        }
        throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
    }

    private static void checkAncestorsAndParent(Path absolute, Path parent) {
        try {
            PathGuards.requireNoLinkAncestors(absolute);
            Optional<BasicFileAttributes> parentAttrs = PathGuards.readPlainIfPresent(parent);
            if (parentAttrs.isEmpty() || !parentAttrs.orElseThrow().isDirectory()) {
                throw new FailureException(ErrorCode.PARENT_MISSING, parent.toString());
            }
        } catch (IOException linkOrIo) {
            throw new FailureException(ErrorCode.RULES_FILE_INVALID, linkOrIo, absolute.toString());
        }
    }

    private static Optional<BasicFileAttributes> readTargetMeta(Path path) {
        try {
            PathGuards.requireNoLinkAncestors(path);
            return PathGuards.readPlainIfPresent(path);
        } catch (IOException linkOrIo) {
            throw new FailureException(ErrorCode.RULES_FILE_INVALID, linkOrIo, path.toString());
        }
    }

    private static byte[] readNoFollow(Path path) {
        try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > MAX_EXISTING_READ_BYTES) {
                    throw new FailureException(ErrorCode.RULES_FILE_INVALID, path.toString());
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException failure) {
            throw new FailureException(ErrorCode.RULES_FILE_INVALID, failure, path.toString());
        }
    }

    private static void writeAtomically(Path parent, Path target, byte[] bytes) {
        Path temp = null;
        try {
            temp = Files.createTempFile(parent, ".veridger-rules-", ".tmp");
            try (OutputStream out = Files.newOutputStream(temp)) {
                out.write(bytes);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            temp = null;
        } catch (IOException failure) {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException cleanupFailed) {
                    failure.addSuppressed(cleanupFailed);
                }
            }
            throw new FailureException(ErrorCode.RULES_FILE_WRITE_FAILED, failure, target.toString(),
                    failure.getMessage() == null ? "I/O error" : failure.getMessage());
        }
    }
}
