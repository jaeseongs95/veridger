// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.Command;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.files.PathGuards;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Prepares an ordered list of files and sends that list to one staged attachment. */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AttachmentsUploadCommand implements Command {

    private static final String FILE_LIST = "file-list";
    private static final String OPERATION_KEY = "operation-key";
    private static final String STAGING = "staging";
    private static final String URL = "url";

    /** The most a file list may hold, and the data of {@code artifact_begin} with one ticket for each file. */
    private static final int MAX_LIST_BYTES = 4 * 1024 * 1024;
    private static final int MAX_STAGING_BYTES = 4 * 1024 * 1024;

    private final UploadClient uploads;
    private final JsonMapper json;
    private final CliOutput output;

    @Override
    public ClientCommand name() {
        return ClientCommand.ATTACHMENTS_UPLOAD;
    }

    @Override
    public Set<String> options() {
        return Set.of(FILE_LIST, OPERATION_KEY, STAGING, URL);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        String mode = CliOptions.onlyOperand(operands);
        if ("plan".equals(mode)) {
            plan(arguments);
        } else if ("send".equals(mode)) {
            send(arguments);
        } else {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
    }

    private void plan(ApplicationArguments args) {
        rejectOptions(args, STAGING, URL);
        String operationKey = CiUploadClient.operationKey(CliOptions.required(args, OPERATION_KEY));
        List<PreparedFile> files = filePaths(args).stream().map(file -> PreparedFile.of(file, null)).toList();
        output.info(json.writeValueAsString(new Plan(operationKey, files)));
    }

    private void send(ApplicationArguments args) {
        rejectOptions(args, OPERATION_KEY);
        List<Path> paths = filePaths(args);
        Staging staging = readStaging(AttachmentsPrepareCommand.parsePath(CliOptions.required(args, STAGING)), paths.size());
        BundleSent result = uploads.sendBundle(paths, staging, CliOptions.valueOrNull(args, URL));
        output.info(json.writeValueAsString(result));
    }

    private static List<Path> filePaths(ApplicationArguments args) {
        Path list = AttachmentsPrepareCommand.parsePath(CliOptions.required(args, FILE_LIST)).toAbsolutePath();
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
            throw invalid(list, "no files listed");
        }
        return paths;
    }

    /** The file that one line of {@code list} names, relative to the folder of the list. */
    private static Path listed(Path list, String line) {
        try {
            return PathGuards.userPath(list.resolveSibling(PathGuards.requireSafeText(line)).toString());
        } catch (InvalidPathException refused) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, refused, line, refused.getReason());
        }
    }

    private Staging readStaging(Path file, int expected) {
        try {
            return Staging.read(json, CliPaths.readText(file, MAX_STAGING_BYTES), expected);
        } catch (IOException | JacksonException failure) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, failure, file.toString(),
                    "expected the artifact_begin data object");
        } catch (IllegalArgumentException another) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, another, file.toString(),
                    String.valueOf(another.getMessage()));
        }
    }

    private static UsageException invalid(Path path, String reason) {
        return new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, path.toString(), reason);
    }

    private static UsageException unreadableFileList(Path path, Throwable cause) {
        return new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, cause, path.toString(),
                "could not read the UTF-8 file list");
    }

    private static void rejectOptions(ApplicationArguments args, String... incompatible) {
        for (String option : incompatible) {
            if (args.containsOption(option)) {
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
