// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;

/**
 * Minimal HTTP and DNS boundary used by {@link HttpOidcKeySource} so SSRF, redirect, timeout, size-cap, and cache
 * protections can be verified deterministically in tests without real network traffic.
 */
public interface OidcHttpTransport {

    /** Raw HTTP GET answer returned by {@link #get}. */
    record Response(int statusCode, String body, String cacheControl) {
    }

    /** Resolves DNS addresses for a hostname. */
    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /** Executes an HTTP GET without following redirects, capping duration at {@code timeout} and body at {@code maxBytes}. */
    Response get(URI uri, Duration timeout, int maxBytes) throws IOException, InterruptedException;
}
