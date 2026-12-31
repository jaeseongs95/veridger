// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.release.ReleaseDownloader;

/**
 * The two downloaders of {@link GitHubReleaseClient}: one for the small documents of a release and one for its jar, which may
 * take longer. Neither is destroyed with the context, because closing a downloader closes the HTTP client, which is a bean of
 * its own.
 */
@Configuration(proxyBeanMethods = false)
public class ReleaseDownloadConfiguration {

    private static final int MAX_REDIRECTS = 3;
    /** The time a whole jar may take; the configured timeout, which is for the small documents, applies when it is longer. */
    private static final Duration JAR_TIME_LIMIT = Duration.ofMinutes(15);

    @Bean(destroyMethod = "")
    ReleaseDownloader releaseDocuments(LedgerAdminProperties properties, @Qualifier("updateHttpClient") HttpClient client) {
        return downloader(properties.update(), client, properties.update().timeout());
    }

    @Bean(destroyMethod = "")
    ReleaseDownloader releaseJars(LedgerAdminProperties properties, @Qualifier("updateHttpClient") HttpClient client) {
        Duration configured = properties.update().timeout();
        Duration limit = configured.compareTo(JAR_TIME_LIMIT) > 0 ? configured : JAR_TIME_LIMIT;
        return downloader(properties.update(), client, limit);
    }

    /** Where the metadata of the latest release is read. */
    static URI latestRelease(LedgerAdminProperties.Update update) {
        String base = update.apiBaseUrl().endsWith("/")
                ? update.apiBaseUrl().substring(0, update.apiBaseUrl().length() - 1)
                : update.apiBaseUrl();
        return URI.create(base + "/repos/" + update.repository() + "/releases/latest");
    }

    private static ReleaseDownloader downloader(LedgerAdminProperties.Update update, HttpClient client, Duration timeLimit) {
        URI latest = latestRelease(update);
        Set<String> hosts = new HashSet<>(update.allowedDownloadHosts());
        String apiHost = latest.getHost();
        if (apiHost != null) {
            hosts.add(apiHost);
        }
        return new ReleaseDownloader(client, hosts, "https".equalsIgnoreCase(latest.getScheme()), MAX_REDIRECTS, timeLimit);
    }
}
