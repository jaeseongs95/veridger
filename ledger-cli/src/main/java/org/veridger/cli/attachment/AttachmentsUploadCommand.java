// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.CliPaths;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.files.PathGuards;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Prepares an ordered list of files and sends that list to one staged attachment. */
@Component
public class AttachmentsUploadCommand implements Command {

    private static final String FILE_LIST = "file-list";
    private static final String OPERATION_KEY = "operation-key";
    private static final String STAGING = "staging";
    private static final String URL = "url";

    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    /** The most a file list may hold, and the data of {@code artifact_begin} with one ticket for each file. */
    private static final int MAX_LIST_BYTES = 4 * 1024 * 1024;
    private static final int MAX_STAGING_BYTES = 4 * 1024 * 1024;

    private final UploadClient uploads;
    private final JsonMapper json;
    private final CliOutput output;

    AttachmentsUploadCommand(UploadClient uploads, JsonMapper json, CliOutput output) {
        this.uploads = uploads;
        this.json = json;
        this.output = output;
    }

    @Override
    public CliCommand name() {
        return CliCommand.ATTACHMENTS_UPLOAD;
    }

    @Override
    public Set<String> options() {
        return Set.of(FILE_LIST, OPERATION_KEY, STAGING, URL);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String mode = operands.getFirst();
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
            throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, refused, line, refused.getReason());
        }
    }

    private Staging readStaging(Path file, int expected) {
        RawStaging staging;
        try {
            staging = json.readValue(CliPaths.readText(file, MAX_STAGING_BYTES), RawStaging.class);
        } catch (IOException | JacksonException failure) {
            throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, failure, file.toString(),
                    "expected the artifact_begin data object");
        }
        if (staging == null || invalidId(staging.attachmentId()) || staging.files() == null
                || staging.files().size() != expected) {
            throw invalid(file, "staged attachment does not match the file list");
        }
        Set<String> ids = new HashSet<>();
        List<StagedFile> validated = new ArrayList<>(expected);
        for (int index = 0; index < expected; index++) {
            RawStagedFile entry = staging.files().get(index);
            if (entry == null || entry.seq() == null || entry.seq() != index || invalidId(entry.uploadId())
                    || !TransferHttp.validTicket(entry.uploadTicket()) || !ids.add(entry.uploadId())) {
                throw invalid(file, "staging entries must have unique upload IDs in file sequence order");
            }
            validated.add(new StagedFile(entry.seq(), entry.uploadId(), entry.uploadTicket()));
        }
        return new Staging(staging.attachmentId(), List.copyOf(validated), staging.transferUrl());
    }

    private static boolean invalidId(@Nullable String id) {
        return id == null || !ID.matcher(id).matches();
    }

    private static UsageException invalid(Path path, String reason) {
        return new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, path.toString(), reason);
    }

    private static UsageException unreadableFileList(Path path, Throwable cause) {
        return new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, cause, path.toString(),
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

    /** The data object of {@code artifact_begin}; {@code transferUrl} is the address the server gave for the transfer, or null. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawStaging(@Nullable String attachmentId, @Nullable List<@Nullable RawStagedFile> files,
            @Nullable String transferUrl) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawStagedFile(@Nullable Integer seq, @Nullable String uploadId, @Nullable String uploadTicket) {
    }

    /** The data object of {@code artifact_begin}; {@code transferUrl} is the address the server gave for the transfer, or null. */
    record Staging(String attachmentId, List<StagedFile> files, @Nullable String transferUrl) {
    }

    record StagedFile(int seq, String uploadId, String uploadTicket) {
    }

    record BundleSent(String attachmentId, List<FileSent> files) {
    }

    record FileSent(int seq, String fileName, long size, String sha256) {
    }
}
