// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.net.http.HttpClient;
import java.time.Duration;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The HTTP client of the tests that talk to a stand-in release feed: HTTP/1.1, no redirects. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestHttpClient {

    private static final HttpClient SHARED = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            // ends only a connection that is stuck, not one of a busy runner; the job of the CI is the last bound
            .connectTimeout(Duration.ofMinutes(5)).build();

    /** One client for all the tests (its connection pool is shared like that of the application). */
    public static HttpClient shared() {
        return SHARED;
    }
}
