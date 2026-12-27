// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.hookclient.CommandRequest;

/**
 * Reads a signed ticket from the first line of a file, or from standard input when the file is {@code -}. A ticket is a
 * credential, so it is never taken from an argument of the command line, where it would stay in the process list, the shell
 * history and the log of a tool call; the same convention as {@code --stdin} of the secret commands. No message holds a byte of
 * the ticket.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class TicketSource {

    private static final String STANDARD_INPUT = "-";

    /** The ticket named by {@code --upload-ticket-file}: a path, or {@code -} for the standard input. */
    static String read(CommandCall call, String source) {
        if (STANDARD_INPUT.equals(source)) {
            return line(call.input(), source);
        }
        Path path = AttachmentsPrepareCommand.parsePath(call, source);
        if (Files.exists(path) && !Files.isRegularFile(path)) {
            // the program that runs the command would wait for the writer of a pipe, also when its caller is long gone
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, CommandCall.shown(source),
                    ErrorPhrase.NOT_A_REGULAR_FILE.text());
        }
        try (InputStream file = Files.newInputStream(path)) {
            return line(file, CommandCall.shown(source));
        } catch (IOException unreadable) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, CommandCall.shown(source),
                    unreadable.getClass().getSimpleName());
        }
    }

    /** The first line, read byte by byte and no further; its line end is not part of the ticket. */
    private static String line(InputStream stream, String where) {
        byte[] line = new byte[CommandRequest.MAX_LINE_BYTES];
        int length = 0;
        try {
            for (int next = stream.read(); next >= 0 && next != '\n'; next = stream.read()) {
                if (length == CommandRequest.MAX_LINE_BYTES) {
                    throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
                }
                line[length++] = (byte) next;
            }
        } catch (IOException unreadable) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, where, unreadable.getClass().getSimpleName());
        }
        if (length > 0 && line[length - 1] == '\r') {
            length--;
        }
        // a ticket is ASCII: every other byte stays a character that no ticket has
        String ticket = new String(line, 0, length, StandardCharsets.ISO_8859_1).strip();
        if (TransferHttp.invalidTicket(ticket)) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return ticket;
    }
}
