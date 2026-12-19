// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** The REST client of the tests that talk to a stand-in release feed: HTTP/1.1, no redirects, short timeouts. */
public final class TestRestClient {

    private static final RestClient SHARED = build();

    private TestRestClient() {
    }

    /** One client for all the tests (its connection pool is shared like that of the application). */
    public static RestClient shared() {
        return SHARED;
    }

    private static RestClient build() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        return RestClient.builder().requestFactory(factory).build();
    }
}
