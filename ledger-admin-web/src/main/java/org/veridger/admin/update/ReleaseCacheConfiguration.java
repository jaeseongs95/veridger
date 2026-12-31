// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.cache.Cache;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The cache of the latest release that {@link UpdateService} read from the feed. */
@Configuration(proxyBeanMethods = false)
public class ReleaseCacheConfiguration {

    /** How long a release that was read answers the next checks. */
    private static final Duration TTL = Duration.ofMinutes(5);

    @Bean
    Cache latestReleaseCache(Clock clock) {
        return latestRelease(clock);
    }

    /** A cache that expires by {@code clock}, the clock of the application, and not by the timer of the JVM. */
    public static Cache latestRelease(Clock clock) {
        return new CaffeineCache("latestRelease", Caffeine.newBuilder().expireAfterWrite(TTL).ticker(() -> {
            Instant now = clock.instant();
            return Math.addExact(Math.multiplyExact(now.getEpochSecond(), 1_000_000_000L), now.getNano());
        }).build());
    }
}
