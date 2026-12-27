// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.migration;

import java.io.IOException;
import java.nio.file.Path;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.migration.MigrationFiles.StepFile;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.testformat.IngestLimits;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Reads and writes the files that the steps of {@code tests-migrate} hand to each other ({@link MigrationFiles}). */
@Component
@RequiredArgsConstructor
public class StepFiles {

    /** The files between the steps are as large as a file of test results may be. */
    private static final int MAX_BYTES = Math.toIntExact(IngestLimits.MAX_FILE_BYTES);

    private final JsonMapper json;

    public byte[] bytesOf(StepFile content) {
        ObjectNode file = json.createObjectNode().put("format", content.format()).put("format_version", MigrationFiles.VERSION);
        json.valueToTree(content).properties().forEach(field -> file.set(field.getKey(), field.getValue()));
        return json.writerWithDefaultPrettyPrinter().writeValueAsBytes(file);
    }

    /** @throws UsageException {@code TESTS_MIGRATE_FILE_INVALID} for a file that is not one of this type */
    public <T extends StepFile> T read(CommandCall call, String raw, Class<T> type) {
        Path file = call.input(raw, ErrorCode.INVALID_OPTION_VALUE);
        try {
            JsonNode root = json.readTree(CliPaths.readText(file, MAX_BYTES));
            if (!root.isObject()) {
                throw new UsageException(ErrorCode.TESTS_MIGRATE_FILE_INVALID, file.toString(),
                        ErrorPhrase.NOT_A_JSON_OBJECT.text());
            }
            return json.treeToValue(root, type);
        } catch (IOException | JacksonException refused) {
            throw new UsageException(ErrorCode.TESTS_MIGRATE_FILE_INVALID, refused, file.toString(), reasonOf(refused));
        }
    }

    /** What the innermost cause says, in one line. */
    public static String reasonOf(Throwable refused) {
        Throwable cause = refused;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null ? cause.getClass().getSimpleName() : message.lines().findFirst().orElse("");
    }
}
