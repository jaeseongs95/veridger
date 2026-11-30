// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.seed.InstallDefaults;
import org.springframework.stereotype.Component;

/**
 * The server address of an attachment transfer. {@code --url} names the server (an MCP endpoint address such as
 * {@code https://host/mcp} is accepted and reduced to {@code https://host}). Without it the address is the {@code transferUrl}
 * that the server gave in the data object of {@code artifact_begin} or {@code artifact_read} (the owner of the server sets it), and
 * without that the transfer goes to the local server (loopback and the MCP port of the install defaults). {@code --url} always wins
 * over the address of the data object. The address of the data object is held to exactly the rules of {@code --url}: it has no
 * user information, query or fragment, so nothing secret can be part of it, and the ticket and the bytes of a file leave the machine
 * only over {@code https}: plain {@code http} is accepted for a loopback host only ({@code localhost}, {@code 127.0.0.0/8},
 * {@code ::1}); there is no option that allows more. So the data object of a server can name an https host, and no other kind of
 * address.
 */
@Component
class TransferEndpoint {

    private final InstallDefaults defaults;

    TransferEndpoint(InstallDefaults defaults) {
        this.defaults = defaults;
    }

    /**
     * The {@code scheme://authority} of the server: the {@code --url} value when there is one, else the {@code transferUrl} of the
     * data object that the server gave ({@code advertised}, held to the same rules), else the local server.
     *
     * @throws UsageException {@code INVALID_OPTION_VALUE} for a {@code --url} that is not allowed,
     *                        {@code ATTACHMENTS_TRANSFER_URL_INVALID} for an address of the data object that is not
     */
    URI resolve(String urlOption, String advertised) {
        if (urlOption != null || advertised == null || advertised.isBlank()) {
            return resolve(urlOption);
        }
        try {
            return resolve(advertised);
        } catch (UsageException notAllowed) {
            throw new UsageException(ErrorCode.ATTACHMENTS_TRANSFER_URL_INVALID, notAllowed);
        }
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
        boolean web = "https".equals(scheme) || "http".equals(scheme) && uri.getHost() != null && isLoopback(uri.getHost());
        if (!web || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return URI.create(scheme + "://" + uri.getRawAuthority());
    }

    /** A loopback host by its name or literal address; an address that is no literal is never looked up. */
    private static boolean isLoopback(String host) {
        String name = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        if ("localhost".equalsIgnoreCase(name)) {
            return true;
        }
        if (!isLiteral(name)) {
            return false;
        }
        try {
            return InetAddress.getByName(name).isLoopbackAddress();
        } catch (UnknownHostException notALiteral) {
            return false;
        }
    }

    /**
     * An IPv4 dotted quad or an IPv6 literal (hex digits and colons, maybe with an embedded IPv4): nothing that needs a
     * lookup. One pass over the characters, so no input can make it slow.
     */
    static boolean isLiteral(String name) {
        return isDottedQuad(name) || isColonLiteral(name);
    }

    /** Four groups of one to three ASCII digits, separated by dots. */
    private static boolean isDottedQuad(String name) {
        int groups = 1;
        int digits = 0;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= '0' && c <= '9') {
                digits++;
                if (digits > 3) {
                    return false;
                }
            } else if (c == '.' && digits > 0) {
                groups++;
                digits = 0;
            } else {
                return false;
            }
        }
        return groups == 4 && digits > 0;
    }

    /** Only hex digits, colons and dots, with at least one colon. */
    private static boolean isColonLiteral(String name) {
        boolean colon = false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == ':') {
                colon = true;
            } else if (!(c == '.' || c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) {
                return false;
            }
        }
        return colon;
    }
}
