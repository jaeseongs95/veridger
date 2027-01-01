// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.LedgerCommand;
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
public class AttachmentsPrepareCommand implements LedgerCommand {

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
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Path file = parsePath(call, operands.getFirst());
        String overrideName = CliOptions.valueOrNull(context, NAME);
        PreparedFile prepared = onGiven(file, operands.getFirst(), () -> PreparedFile.of(file, overrideName));
        call.output().info(json.writeValueAsString(prepared));
    }

    /** Works on a file that a person gave as {@code raw}: what refuses the file names it as the person did. */
    static <T> T onGiven(Path file, String raw, Supplier<T> work) {
        try {
            return work.get();
        } catch (UsageException refused) {
            String[] words = refused.arguments().toArray(String[]::new);
            if (words.length == 0 || !Objects.equals(words[0], file.toString())) {
                throw refused;
            }
            words[0] = CommandCall.shown(raw);
            throw new UsageException(refused.code(), refused, words);
        }
    }

    static Path parsePath(CommandCall call, String raw) {
        try {
            return call.path(raw);
        } catch (InvalidPathException invalid) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, invalid, raw, invalid.getReason());
        }
    }
}
