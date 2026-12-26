// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.veridger.domain.value.VisibleText;

/**
 * How the files of the attachments reach the server ({@code ledger.attachments.transfer.*}). The files go with
 * {@code ledger-cli attachments-upload} and {@code attachments-download} over HTTP; the MCP tool {@code artifact_chunk} is for a
 * client that has no HTTP path to the server, and only the owner turns it on.
 *
 * @param url       the address of this server for that HTTP transfer, {@code https://<host>} (or {@code http://localhost:<port>}, a
 *                  server that is reached on the machine it runs on): {@code artifact_begin} and {@code artifact_read} give it to the
 *                  client as {@code transferUrl}, so the client needs no {@code --url}. It is the address the operator's reverse proxy
 *                  serves, which the installer knows from {@code --mcp-host}. Without it nothing is given and the client uses its
 *                  own {@code --url}, or the local server. It has no user information, path, query or fragment, so nothing secret can
 *                  be part of it; a value that is not such an address stops the start
 * @param mcpChunks whether {@code artifact_chunk} takes file bytes. Off by default: the tool answers
 *                  {@code ARTIFACT_MCP_CHUNK_DISABLED} and stores nothing. Only the owner sets it, in the settings of the server
 */
@ConfigurationProperties(prefix = "ledger.attachments.transfer")
public record AttachmentTransferProperties(@Nullable String url, @DefaultValue("false") boolean mcpChunks) {

    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    public AttachmentTransferProperties {
        url = normalized(url);
    }

    /** {@code scheme://authority} of the setting, or null when there is none. */
    private static @Nullable String normalized(@Nullable String text) {
        if (!VisibleText.hasVisibleGlyph(text)) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(VisibleText.stripEdges(text));
        } catch (IllegalArgumentException notAUri) {
            throw invalid(notAUri);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean secure = "https".equals(scheme);
        boolean local = "http".equals(scheme) && LOCAL_HOSTS.contains(host);
        boolean bare = uri.getUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && (uri.getRawPath() == null || uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()));
        if (host.isEmpty() || !bare || !(secure || local)) {
            throw invalid();
        }
        return scheme + "://" + uri.getRawAuthority();
    }

    private static IllegalArgumentException invalid() {
        return invalid(null);
    }

    private static IllegalArgumentException invalid(@Nullable Throwable cause) {
        return new IllegalArgumentException(
                "ledger.attachments.transfer.url is not an https address of the server (or an http address of "
                        + "this machine) without user information, path, query or fragment",
                cause);
    }
}
