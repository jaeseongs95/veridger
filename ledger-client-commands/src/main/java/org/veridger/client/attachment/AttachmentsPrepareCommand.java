// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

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
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code attachments-prepare <file> [--name=<name>]}: measures a local regular file in one streaming pass and prints
 * JSON {@code {fileName, size, sha256, mediaType}} for {@code artifact_begin}. Connects to neither database nor server.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AttachmentsPrepareCommand implements Command {

    static final String NAME = "name";

    private final JsonMapper json;

    @Override
    public ClientCommand name() {
        return ClientCommand.ATTACHMENTS_PREPARE;
    }

    @Override
    public Set<String> options() {
        return Set.of(NAME);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Path file = parsePath(call, operands.getFirst());
        String overrideName = CliOptions.valueOrNull(arguments, NAME);
        PreparedFile prepared = PreparedFile.of(file, overrideName);
        call.output().info(json.writeValueAsString(prepared));
    }

    static Path parsePath(CommandCall call, String raw) {
        try {
            return call.path(raw);
        } catch (InvalidPathException invalid) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, invalid, raw, invalid.getReason());
        }
    }
}
