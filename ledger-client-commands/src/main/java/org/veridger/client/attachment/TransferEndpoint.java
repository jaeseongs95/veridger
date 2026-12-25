// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.URI;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.net.WebAddress;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.UsageException;

/**
 * The server address of an attachment transfer. {@code --url} names the server (an MCP endpoint address such as
 * {@code https://host/mcp} is accepted and reduced to {@code https://host}). Without it the address is the {@code transferUrl}
 * that the server gave in the data object of {@code artifact_begin} or {@code artifact_read} (the owner of the server sets it), and
 * without that the transfer goes to the local server (loopback and the MCP port of {@link InstallDefaults}). {@code --url} always wins
 * over the address of the data object. The address of the data object is held to exactly the rules of {@code --url}: it has no
 * user information, query or fragment, so nothing secret can be part of it, and the ticket and the bytes of a file leave the machine
 * only over {@code https}: plain {@code http} is accepted for a loopback host only ({@code localhost}, {@code 127.0.0.0/8},
 * {@code ::1}); there is no option that allows more. So the data object of a server can name a host over https, and no other kind of
 * address.
 */
@Component
@RequiredArgsConstructor
class TransferEndpoint {

    private final InstallDefaults defaults;

    /**
     * The {@code scheme://authority} of the server: the {@code --url} value when there is one, else the {@code transferUrl} of the
     * data object that the server gave ({@code advertised}, held to the same rules), else the local server.
     *
     * @throws UsageException {@code INVALID_OPTION_VALUE} for a {@code --url} that is not allowed,
     *                        {@code ATTACHMENTS_TRANSFER_URL_INVALID} for an address of the data object that is not
     */
    URI resolve(@Nullable String urlOption, @Nullable String advertised) {
        if (urlOption != null || advertised == null || advertised.isBlank()) {
            return resolve(urlOption);
        }
        try {
            return resolve(advertised);
        } catch (UsageException notAllowed) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_TRANSFER_URL_INVALID, notAllowed);
        }
    }

    /** The {@code scheme://authority} of the server for the {@code --url} value, or of the local server when it is null. */
    URI resolve(@Nullable String urlOption) {
        URI uri;
        try {
            uri = URI.create((urlOption == null ? "http://127.0.0.1:" + defaults.mcpPort() : urlOption).strip());
        } catch (IllegalArgumentException notAUri) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, notAUri);
        }
        if (!WebAddress.isAllowed(uri) || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return URI.create(uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getRawAuthority());
    }
}
