// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.Serial;
import java.util.List;
import lombok.Getter;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliException;

/**
 * Why a transfer of {@link AttachmentTransfers} did not happen: a code, and a message for whoever asked for it. Neither names a
 * ticket or the address of the server.
 */
@Getter
public final class TransferException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;
    private static final String SAME_CALL_AGAIN = " Make the same call again: an upload goes on where the server stands.";

    private final String code;

    TransferException(CliException failure) {
        super(explained(failure), failure);
        code = failure.code().name();
    }

    /** The arguments of the codes are those of the messages of the commands (client-messages.properties). */
    private static String explained(CliException failure) {
        List<String> about = failure.arguments();
        return switch (failure.code()) {
            case ClientErrorCode.ATTACHMENTS_FILE_INVALID ->
                    "The file " + about.getFirst() + " cannot be transferred: " + about.get(1) + ".";
            case ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED ->
                    "The server refused the transfer (HTTP " + about.get(1) + ", code " + about.get(2) + ")." + SAME_CALL_AGAIN;
            case ClientErrorCode.ATTACHMENTS_TRANSFER_BUSY -> "The server is still busy with a part of the file." + SAME_CALL_AGAIN;
            case ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED ->
                    "The transfer broke off (" + about.get(1) + ")." + SAME_CALL_AGAIN;
            case ClientErrorCode.CLIENT_VERSION_UNSUPPORTED -> "The server is of major version " + about.get(2)
                    + " and this program is of version " + about.get(1) + ": update the client hook of this PC.";
            default -> "The server gave an address for the transfer that no file is sent to: it has to be https.";
        };
    }
}
