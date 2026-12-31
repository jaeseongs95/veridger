// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.net.http.HttpClient;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.GenericApplicationContext;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.console.HttpClientConfiguration;
import org.veridger.release.ChecksumVerifier;

/**
 * The parts of the update as Spring connects them for a test: the release client and the update service over the
 * configurations of the product.
 */
public final class UpdateTestBeans {

    /** The client of the release feed over an HTTP client that is given to it. */
    @Import({ReleaseDownloadConfiguration.class, GitHubReleaseClient.class})
    @ImportAutoConfiguration(JacksonAutoConfiguration.class)
    public static class ReleaseFeed {
    }

    /** The HTTP clients of the product, which reach the network. */
    @Import(HttpClientConfiguration.class)
    @ImportAutoConfiguration(RestClientAutoConfiguration.class)
    public static class OverTheNetwork {
    }

    /** The update service with the release feed and the queue on its update folder. */
    @Import({ReleaseFeed.class, FileUpdateQueue.class, UpdateService.class, ReleaseCacheConfiguration.class})
    public static class Updates {
    }

    private UpdateTestBeans() {
    }

    /** The release client of an installation with these settings, over the HTTP client of the product. */
    public static GitHubReleaseClient releaseClient(AdminTestBeans beans, LedgerAdminProperties properties) {
        return beans.open(givens -> givens.registerBean(LedgerAdminProperties.class, () -> properties),
                OverTheNetwork.class, ReleaseFeed.class).getBean(GitHubReleaseClient.class);
    }

    /** The release client of an installation with these settings, over {@code standIn} in place of the network. */
    public static GitHubReleaseClient releaseClient(AdminTestBeans beans, LedgerAdminProperties properties,
            HttpClient standIn) {
        return beans.open(givens -> {
            givens.registerBean(LedgerAdminProperties.class, () -> properties);
            givens.registerBean("updateHttpClient", HttpClient.class, () -> standIn);
        }, ReleaseFeed.class).getBean(GitHubReleaseClient.class);
    }

    /**
     * The update service of an installation with these settings, whose installed version is the configured one, with the
     * release client over the network and the queue on its update folder.
     *
     * @param verifier a stand-in for the signature check, or null for the one of the product with its pinned key
     */
    public static UpdateService overTheNetwork(AdminTestBeans beans, LedgerAdminProperties properties, int schemaVersion,
            @Nullable ChecksumVerifier verifier, Clock clock, Executor executor) {
        return network(beans, properties, schemaVersion, verifier, clock, executor).getBean(UpdateService.class);
    }

    /** The update console over the service that {@link #overTheNetwork} describes. */
    public static UpdateController consoleOverTheNetwork(AdminTestBeans beans, LedgerAdminProperties properties,
            int schemaVersion, @Nullable ChecksumVerifier verifier, Clock clock, Executor executor) {
        return network(beans, properties, schemaVersion, verifier, clock, executor, UpdateController.class)
                .getBean(UpdateController.class);
    }

    private static BeanFactory network(AdminTestBeans beans, LedgerAdminProperties properties, int schemaVersion,
            @Nullable ChecksumVerifier verifier, Clock clock, Executor executor, Class<?>... targets) {
        List<Class<?>> parts = new ArrayList<>(List.of(OverTheNetwork.class, Updates.class));
        if (verifier == null) {
            parts.add(UpdateConfiguration.class);
        }
        parts.addAll(List.of(targets));
        return beans.open(given(properties, schemaVersion, verifier, clock, build(properties.update().currentVersion()),
                executor), parts.toArray(Class<?>[]::new));
    }

    /**
     * The update service over the release feed and the queue that are given to it.
     *
     * @param verifier a stand-in for the signature check, or null for the one of the product with its pinned key
     */
    public static UpdateService over(AdminTestBeans beans, LedgerAdminProperties properties, ReleaseClient releases,
            UpdateQueue queue, @Nullable ChecksumVerifier verifier, Clock clock, BuildProperties build, Executor executor) {
        Class<?>[] parts = verifier == null
                ? new Class<?>[] {UpdateService.class, ReleaseCacheConfiguration.class, UpdateConfiguration.class}
                : new Class<?>[] {UpdateService.class, ReleaseCacheConfiguration.class};
        return beans.open(given(properties, 12, verifier, clock, build, executor).andThen(givens -> {
            givens.registerBean(ReleaseClient.class, () -> releases);
            givens.registerBean(UpdateQueue.class, () -> queue);
        }), parts).getBean(UpdateService.class);
    }

    /** The build information of an installation of {@code version}. */
    public static BuildProperties build(String version) {
        Properties entries = new Properties();
        entries.setProperty("version", version);
        return new BuildProperties(entries);
    }

    private static Consumer<GenericApplicationContext> given(LedgerAdminProperties properties, int schemaVersion,
            @Nullable ChecksumVerifier verifier, Clock clock, BuildProperties build, Executor executor) {
        return givens -> {
            givens.registerBean(LedgerAdminProperties.class, () -> properties);
            givens.registerBean(SchemaVersionSource.class, () -> () -> schemaVersion);
            if (verifier != null) {
                givens.registerBean(ChecksumVerifier.class, () -> verifier);
            }
            givens.registerBean(Clock.class, () -> clock);
            givens.registerBean(BuildProperties.class, () -> build);
            givens.registerBean("applicationTaskExecutor", Executor.class, () -> executor);
        };
    }
}
