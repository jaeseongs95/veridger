// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The one rule for an address that a program of the client side connects to or opens: {@code https}, or plain {@code http} for a
 * loopback host only ({@code localhost}, {@code 127.0.0.0/8}, {@code ::1}). Whatever the program sends there (a bearer token, a
 * ticket, the bytes of a file, the sign-in of a user) never leaves the machine in the clear, and there is no option that allows more.
 *
 * <p>The server of the word {@code connect} and, in {@code ledger-cli}, the attachment transfer, the {@code --url} of
 * {@code mcp-check}, every address that the OAuth metadata of a server names and the address that is opened in the browser are held
 * to it. The rule says nothing about user information, a query or a
 * fragment: each caller decides that for itself, because what may be part of an address differs (a {@code --url} may carry
 * no query, an authorization endpoint may).
 *
 * <p>A host that is no literal address is never looked up: only the name {@code localhost} and the literal addresses can be
 * loopback, so judging an address makes no network request and a name that a resolver could point at this machine is a
 * remote one.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WebAddress {

    /**
     * Whether the address is an absolute {@code https} address with a host, or an {@code http} address with a loopback host.
     * An address without a scheme, with another scheme (also an opaque one such as {@code javascript:}) or without a host is
     * not allowed.
     */
    public static boolean isAllowed(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null) {
            return false;
        }
        return "https".equals(scheme) || "http".equals(scheme) && isLoopback(host);
    }

    /** Whether the address has a host that is not a loopback host. */
    public static boolean isRemote(URI uri) {
        String host = uri.getHost();
        return host != null && !isLoopback(host);
    }

    /** A loopback host by its name or literal address; an address that is no literal is never looked up. */
    public static boolean isLoopback(String host) {
        String name = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        if ("localhost".equalsIgnoreCase(name)) {
            return true;
        }
        InetAddress address = literal(name);
        return address != null && address.isLoopbackAddress();
    }

    /** An IPv4 address of four numbers or an IPv6 address without a zone. */
    public static boolean isLiteral(String name) {
        return literal(name) != null;
    }

    /**
     * The address that the text is, or null when it is none. {@link InetAddress#ofLiteral} looks up no name; it also reads an IPv4
     * address of fewer numbers and an IPv6 address in brackets or with a zone, which are no address here, so the form is judged first.
     */
    private static @Nullable InetAddress literal(String name) {
        if (!isDottedQuad(name) && !isColonLiteral(name)) {
            return null;
        }
        try {
            return InetAddress.ofLiteral(name);
        } catch (IllegalArgumentException noAddress) {
            return null;
        }
    }

    /** Four groups of one to three ASCII digits, separated by dots; that each is at most 255 is judged by {@link #literal}. */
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
