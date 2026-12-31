// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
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
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code attachments-send <file> --upload-id=<id> --upload-ticket-file=<file|-> [--url=<url>]}: uploads chunks of a local regular
 * file directly to the running server over HTTP with the signed upload ticket from {@code artifact_begin}, read from the first line
 * of a file or of the standard input (never from an argument). Needs no database,
 * no MCP connection and no sign-in.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AttachmentsSendCommand implements LedgerCommand {

    static final String UPLOAD_ID = "upload-id";
    static final String UPLOAD_TICKET_FILE = "upload-ticket-file";
    static final String URL = "url";

    private final UploadClient client;
    private final JsonMapper json;

    @Override
    public ClientCommand name() {
        return ClientCommand.ATTACHMENTS_SEND;
    }

    @Override
    public Set<String> options() {
        return Set.of(UPLOAD_ID, UPLOAD_TICKET_FILE, URL);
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
        Path file = AttachmentsPrepareCommand.parsePath(call, operands.getFirst());
        String uploadId = CliOptions.required(context, UPLOAD_ID);
        String url = CliOptions.valueOrNull(context, URL);
        String ticket = TicketSource.read(call, CliOptions.required(context, UPLOAD_TICKET_FILE));
        switch (AttachmentsPrepareCommand.onGiven(file, operands.getFirst(),
                () -> client.send(call, file, uploadId, ticket, url))) {
            case UploadClient.Sent sent -> call.output().info(json.writeValueAsString(sent));
            case UploadClient.Stopped stopped -> throw new FailureException(ClientErrorCode.ATTACHMENTS_UPLOAD_STOPPED,
                    stopped.message(), String.valueOf(stopped.received()), String.valueOf(stopped.nextSequence()));
        }
    }
}
