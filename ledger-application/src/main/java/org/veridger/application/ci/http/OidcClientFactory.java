// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci.http;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.util.Timeout;

/** Builds the HTTP client of one exchange with the issuer at the checked addresses. */
@FunctionalInterface
interface OidcClientFactory {
    CloseableHttpClient client(URI uri, List<InetAddress> addresses, Timeout limit);
}
