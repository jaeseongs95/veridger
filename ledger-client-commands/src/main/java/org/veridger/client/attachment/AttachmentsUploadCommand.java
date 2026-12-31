// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.files.PathGuards;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Prepares an ordered list of files and sends that list to one staged attachment. */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AttachmentsUploadCommand implements LedgerCommand {

    private static final String FILE_LIST = "file-list";
    private static final String OPERATION_KEY = "operation-key";
    private static final String STAGING = "staging";
    private static final String URL = "url";

    /** The most a file list may hold, and the data of {@code artifact_begin} with one ticket for each file. */
    private static final int MAX_LIST_BYTES = 4 * 1024 * 1024;
    private static final int MAX_STAGING_BYTES = 4 * 1024 * 1024;

    private final UploadClient uploads;
    private final JsonMapper json;

    @Override
    public ClientCommand name() {
        return ClientCommand.ATTACHMENTS_UPLOAD;
    }

    @Override
    public Set<String> options() {
        return Set.of(FILE_LIST, OPERATION_KEY, STAGING, URL);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        String mode = CliOptions.onlyOperand(operands);
        if ("plan".equals(mode)) {
            plan(context, call);
        } else if ("send".equals(mode)) {
            send(context, call);
        } else {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
    }

    private void plan(CommandContext args, CommandCall call) {
        rejectOptions(args, STAGING, URL);
        String operationKey = CiUploadClient.operationKey(CliOptions.required(args, OPERATION_KEY));
        List<PreparedFile> files = filePaths(args, call).stream().map(file -> PreparedFile.of(file, null)).toList();
        call.output().info(json.writeValueAsString(new Plan(operationKey, files)));
    }

    private void send(CommandContext args, CommandCall call) {
        rejectOptions(args, OPERATION_KEY);
        List<Path> paths = filePaths(args, call);
        String raw = CliOptions.required(args, STAGING);
        Staging staging = readStaging(AttachmentsPrepareCommand.parsePath(call, raw), CommandCall.shown(raw), paths.size());
        BundleSent result = uploads.sendBundle(paths, staging, CliOptions.valueOrNull(args, URL));
        call.output().info(json.writeValueAsString(result));
    }

    private static List<Path> filePaths(CommandContext args, CommandCall call) {
        Path list = AttachmentsPrepareCommand.parsePath(call, CliOptions.required(args, FILE_LIST));
        String raw;
        try {
            raw = CliPaths.readText(list, MAX_LIST_BYTES);
        } catch (IOException failure) {
            throw unreadableFileList(list, failure);
        }
        List<Path> paths = raw.lines().filter(line -> !line.isBlank())
                .map(line -> listed(list, line))
                .toList();
        if (paths.isEmpty()) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, list.toString(), ErrorPhrase.NO_FILES_LISTED.text());
        }
        return paths;
    }

    /** The file that one line of {@code list} names, relative to the folder of the list. */
    private static Path listed(Path list, String line) {
        try {
            return PathGuards.userPath(Objects.requireNonNull(list.getParent()), line);
        } catch (InvalidPathException refused) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, refused, line, refused.getReason());
        }
    }

    private Staging readStaging(Path file, String shown, int expected) {
        try {
            return Staging.read(json, CliPaths.readText(file, MAX_STAGING_BYTES), expected);
        } catch (IOException | JacksonException failure) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, failure, shown,
                    "expected the artifact_begin data object");
        } catch (IllegalArgumentException another) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, another, shown,
                    String.valueOf(another.getMessage()));
        }
    }

    private static UsageException unreadableFileList(Path path, Throwable cause) {
        return new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, cause, path.toString(),
                "could not read the UTF-8 file list");
    }

    private static void rejectOptions(CommandContext args, String... incompatible) {
        for (String option : incompatible) {
            if (CliOptions.given(args, option)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
        }
    }

    private record Plan(String operationKey, List<PreparedFile> files) {
    }

    record BundleSent(String attachmentId, List<FileSent> files) {
    }

    record FileSent(int seq, String fileName, long size, String sha256) {
    }
}
