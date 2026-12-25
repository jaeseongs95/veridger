// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.StandardInput;
import org.veridger.commandline.UsageException;

/**
 * Reads a signed ticket from the first line of a file, or from standard input when the file is {@code -}. A ticket is a
 * credential, so it is never taken from an argument of the command line, where it would stay in the process list, the shell
 * history and the log of a tool call; the same convention as {@code --stdin} of the secret commands. No message holds a byte of
 * the ticket.
 */
@Component
@RequiredArgsConstructor
class TicketSource {

    private static final String STANDARD_INPUT = "-";
    private static final int MAX_LINE_BYTES = 4096;

    private final StandardInput standardInput;

    /** The ticket named by {@code --upload-ticket-file}: a path, or {@code -} for the standard input. */
    String read(String source) {
        if (STANDARD_INPUT.equals(source)) {
            return line(standardInput.stream(), source);
        }
        Path path = AttachmentsPrepareCommand.parsePath(source);
        try (InputStream file = Files.newInputStream(path)) {
            return line(file, path.toString());
        } catch (IOException unreadable) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, path.toString(),
                    unreadable.getClass().getSimpleName());
        }
    }

    /** The first line, read byte by byte and no further; its line end is not part of the ticket. */
    private static String line(InputStream stream, String where) {
        byte[] line = new byte[MAX_LINE_BYTES];
        int length = 0;
        try {
            for (int next = stream.read(); next >= 0 && next != '\n'; next = stream.read()) {
                if (length == MAX_LINE_BYTES) {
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
        String ticket = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(line, 0, length)).toString().strip();
        if (TransferHttp.invalidTicket(ticket)) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return ticket;
    }
}
