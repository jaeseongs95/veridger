// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci.http;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Minimal HTTP and DNS boundary used by {@link HttpOidcKeySource} so SSRF, redirect, timeout, size-cap, and cache
 * protections can be verified deterministically in tests without real network traffic.
 */
public interface OidcHttpTransport {

    /** Raw HTTP GET answer returned by {@link #get}. */
    record Response(int statusCode, @Nullable String body, @Nullable String cacheControl) {
    }

    /** Resolves DNS addresses for a hostname. */
    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /**
     * Executes an HTTP GET to {@code addresses}, the addresses of the host of {@code uri} that were checked, and to no other:
     * the host is not looked up again, so the server reached is the one that was checked. No redirect is followed, the
     * request ends within {@code timeout}, and the body is capped at {@code maxBytes}.
     */
    Response get(URI uri, List<InetAddress> addresses, Duration timeout, int maxBytes) throws IOException, InterruptedException;
}
