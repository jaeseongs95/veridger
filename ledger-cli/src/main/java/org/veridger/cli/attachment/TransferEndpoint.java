// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import java.net.URI;
import java.util.Locale;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.seed.InstallDefaults;
import org.springframework.stereotype.Component;

/**
 * The server address of an attachment transfer. {@code --url} names the server (an MCP endpoint address such as
 * {@code https://host/mcp} is accepted and reduced to {@code https://host}); without it the transfer goes to the local
 * server (loopback and the MCP port of the install defaults). The address is chosen by the operator and never by a plan or a
 * ticket, so a forged plan cannot send a ticket to another host. It has no user information, query or fragment, so nothing
 * secret can be part of it.
 */
@Component
class TransferEndpoint {

    private final InstallDefaults defaults;

    TransferEndpoint(InstallDefaults defaults) {
        this.defaults = defaults;
    }

    /** The {@code scheme://authority} of the server for the {@code --url} value, or of the local server when it is null. */
    URI resolve(String urlOption) {
        URI uri;
        try {
            uri = URI.create((urlOption == null ? "http://127.0.0.1:" + defaults.mcpPort() : urlOption).strip());
        } catch (IllegalArgumentException notAUri) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, notAUri);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean web = "http".equals(scheme) || "https".equals(scheme);
        if (!web || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return URI.create(scheme + "://" + uri.getRawAuthority());
    }
}
