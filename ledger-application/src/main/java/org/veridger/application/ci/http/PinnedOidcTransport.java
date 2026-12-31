// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci.http;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;
import lombok.RequiredArgsConstructor;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.util.Timeout;

/**
 * The transport of the server: Apache HttpClient with a resolver that answers the host of the request with the checked
 * addresses only (the HTTP client of the JDK always looks the host up itself). TLS is verified against the host name of the
 * URI with the trust store of the JVM; no redirect, retry, cookie or proxy of the system is used. Connecting and each read
 * wait at most the timeout, and a body still arriving once the timeout has passed is refused. The time limit of the exchange
 * is measured with {@code nanoClock} and starts once the client is built, so a slow build never counts against the issuer.
 */
@RequiredArgsConstructor
final class PinnedOidcTransport implements OidcHttpTransport {

    private final LongSupplier nanoClock;
    private final OidcClientFactory clients;

    @Override
    public Response get(URI uri, List<InetAddress> addresses, Duration timeout, int maxBytes) throws IOException {
        try (CloseableHttpClient client = clients.client(uri, addresses, Timeout.of(timeout))) {
            HttpGet get = new HttpGet(uri);
            get.setHeader("Accept", "application/json");
            // the limit is the time of the exchange with the issuer: it starts when the request goes out, after the
            // client is built, so that building it never counts against the issuer
            long deadline = nanoClock.getAsLong() + timeout.toNanos();
            return client.execute(get, response -> {
                int status = response.getCode();
                Header cacheHeader = response.getFirstHeader("Cache-Control");
                String cacheControl = cacheHeader == null ? "" : cacheHeader.getValue();
                HttpEntity entity = response.getEntity();
                if (status != 200 || entity == null) {
                    // the client reads what is left of a body to use the connection again, for as long as the issuer sends:
                    // the connection of an answer that is not read to its end is dropped instead
                    get.abort();
                    return new Response(status, "", cacheControl);
                }
                try (InputStream in = entity.getContent()) {
                    byte[] bytes;
                    try {
                        bytes = HttpOidcKeySource.readBounded(in, maxBytes, deadline, nanoClock);
                    } catch (IOException refused) {
                        get.abort();
                        throw refused;
                    }
                    // a new decoder reports bytes that are not UTF-8 instead of replacing them
                    String body = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                    return new Response(status, body, cacheControl);
                }
            });
        }
    }
}
