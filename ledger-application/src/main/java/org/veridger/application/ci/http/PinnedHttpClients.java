// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci.http;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import lombok.RequiredArgsConstructor;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.core5.util.Timeout;

/**
 * The client of one exchange: connections only to the checked addresses, within the limit, without redirects, retries
 * or cookies. The client owns its connection manager and closes it; a manager whose client cannot be built is closed here.
 * The certificate must name the host of the URI, whatever the context trusts.
 */
@RequiredArgsConstructor
final class PinnedHttpClients implements OidcClientFactory {

    /** The trust of one exchange; asked each time, so that a changed trust store of the JVM is read again. */
    private final Supplier<SSLContext> tls;

    @Override
    public CloseableHttpClient client(URI uri, List<InetAddress> addresses, Timeout limit) {
        PoolingHttpClientConnectionManager connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(new HttpOidcKeySource.PinnedAddresses(uri.getHost(), addresses))
                .setTlsSocketStrategy(new DefaultClientTlsStrategy(tls.get(), HostnameVerificationPolicy.BUILTIN, null))
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(limit).setSocketTimeout(limit).build())
                .build();
        boolean built = false;
        try {
            RequestConfig request = RequestConfig.custom().setRedirectsEnabled(false).setResponseTimeout(limit).build();
            CloseableHttpClient client = HttpClients.custom().setConnectionManager(connections)
                    .setDefaultRequestConfig(request).disableRedirectHandling().disableAutomaticRetries()
                    .disableCookieManagement().build();
            built = true;
            return client;
        } finally {
            if (!built) {
                connections.close();
            }
        }
    }
}
