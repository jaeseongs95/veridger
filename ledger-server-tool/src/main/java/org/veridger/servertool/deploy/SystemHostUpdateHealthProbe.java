// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import org.veridger.release.ResponseDeadline;

/**
 * Production {@link HostUpdateHealthProbe} backed by {@link HttpClient}, querying loopback {@code 127.0.0.1:<port>/healthz}
 * directly with redirects and proxies disabled, a strict response byte cap and one time limit for the whole answer.
 */
public final class SystemHostUpdateHealthProbe implements HostUpdateHealthProbe {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(2);
    static final int MAX_BODY_BYTES = 64 * 1024;
    private static final int HTTP_OK = 200;
    private static final int BUFFER_BYTES = 4096;
    private static final int MIN_PORT = 1;
    private static final int MAX_PORT = 65_535;

    private final HttpClient httpClient;
    private final boolean ownsClient;
    private final Duration requestTimeout;

    /** Creates a probe that owns a direct, non-redirecting loopback {@link HttpClient}. */
    public static SystemHostUpdateHealthProbe defaultProbe() {
        return new SystemHostUpdateHealthProbe(DEFAULT_TIMEOUT);
    }

    /** Creates a probe that owns an {@link HttpClient} with the given connect and request timeout. */
    public SystemHostUpdateHealthProbe(Duration timeout) {
        this.requestTimeout = requirePositive(timeout);
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(ProxySelector.of(null))
                .connectTimeout(this.requestTimeout)
                .build();
        this.ownsClient = true;
    }

    /** Creates a probe backed by a caller-owned {@link HttpClient} configured with {@link HttpClient.Redirect#NEVER}. */
    public SystemHostUpdateHealthProbe(HttpClient httpClient, Duration timeout) {
        Objects.requireNonNull(httpClient, "httpClient");
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("httpClient must use Redirect.NEVER");
        }
        this.httpClient = httpClient;
        this.ownsClient = false;
        this.requestTimeout = requirePositive(timeout);
    }

    @Override
    public ProbeResult probe(int port) throws InterruptedException {
        if (port < MIN_PORT || port > MAX_PORT) {
            throw new IllegalArgumentException("port must be between " + MIN_PORT + " and " + MAX_PORT);
        }
        URI target = URI.create("http://127.0.0.1:" + port + "/healthz");
        HttpRequest request = HttpRequest.newBuilder(target)
                .GET()
                .timeout(requestTimeout)
                .build();
        ResponseDeadline deadline = ResponseDeadline.after(requestTimeout);
        HttpResponse<InputStream> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException unreachable) {
            return ProbeResult.unhealthy("no answer (" + unreachable.getClass().getSimpleName() + ")");
        } catch (IllegalArgumentException malformed) {
            // the client throws this for an answer whose Content-Length is no number
            return ProbeResult.unhealthy("invalid answer (" + malformed.getClass().getSimpleName() + ")");
        }
        try (InputStream body = deadline.guard(response.body())) {
            int status = response.statusCode();
            if (status != HTTP_OK) {
                return ProbeResult.unhealthy("HTTP " + status);
            }
            String text = readBoundedUtf8(body);
            return HostUpdateHealthProbe.isUpBody(text)
                    ? ProbeResult.healthy()
                    : ProbeResult.unhealthy("the answer was not UP");
        } catch (IOException readFailure) {
            return ProbeResult.unhealthy("unreadable response (" + readFailure.getClass().getSimpleName() + ")");
        }
    }

    @Override
    public void close() {
        if (ownsClient) {
            httpClient.close();
        }
    }

    private static String readBoundedUtf8(InputStream body) throws IOException {
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        byte[] buffer = new byte[BUFFER_BYTES];
        int total = 0;
        while (true) {
            int read = body.read(buffer);
            if (read < 0) {
                break;
            }
            if (read == 0) {
                continue;
            }
            int keep = Math.min(read, MAX_BODY_BYTES - total);
            if (keep > 0) {
                captured.write(buffer, 0, keep);
                total += keep;
            }
            if (total >= MAX_BODY_BYTES) {
                break;
            }
        }
        return captured.toString(StandardCharsets.UTF_8);
    }

    private static Duration requirePositive(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        return timeout;
    }
}
