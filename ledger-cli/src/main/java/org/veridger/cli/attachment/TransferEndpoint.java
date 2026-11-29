// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.seed.InstallDefaults;
import org.springframework.stereotype.Component;

/**
 * The server address of an attachment transfer. {@code --url} names the server (an MCP endpoint address such as
 * {@code https://host/mcp} is accepted and reduced to {@code https://host}); without it the transfer goes to the local
 * server (loopback and the MCP port of the install defaults). The address is chosen by the operator and never by a plan or a
 * ticket, so a forged plan cannot send a ticket to another host. It has no user information, query or fragment, so nothing
 * secret can be part of it. The ticket and the bytes of a file leave the machine only over {@code https}: plain {@code http} is
 * accepted for a loopback host only ({@code localhost}, {@code 127.0.0.0/8}, {@code ::1}); there is no option that allows more.
 */
@Component
class TransferEndpoint {

    /** An IPv4 dotted quad or an IPv6 literal (hex digits and colons, maybe with an embedded IPv4): nothing that needs a lookup. */
    private static final Pattern LITERAL = Pattern.compile("(?:\\d{1,3}\\.){3}\\d{1,3}|[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*");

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
        if (!LITERAL.matcher(name).matches()) {
            return false;
        }
        try {
            return InetAddress.getByName(name).isLoopbackAddress();
        } catch (UnknownHostException notALiteral) {
            return false;
        }
    }
}
