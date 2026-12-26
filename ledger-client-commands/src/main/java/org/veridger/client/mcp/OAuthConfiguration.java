// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.function.UnaryOperator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.client.HttpConnections;
import org.veridger.commandline.ProcessUser;
import org.veridger.files.WellKnownAccounts;
import tools.jackson.databind.json.JsonMapper;

/** The sign-in of the commands: the credentials are kept in the home folder of the user, whose browser is opened. */
@Configuration(proxyBeanMethods = false)
class OAuthConfiguration {

    @Bean
    OAuthTokenCache oauthTokenCache(JsonMapper json, ProcessUser processUser) {
        return new OAuthTokenCache(json, processUser, userHomeDirectory(), WellKnownAccounts.host(), UnaryOperator.identity(),
                OAuthTokenCache.LOCK_WAIT);
    }

    /** What the state and the code verifier of a sign-in are made of; a {@code @Bean} method because it is a class of the JDK. */
    @Bean
    SecureRandom secureRandom() {
        return new SecureRandom();
    }

    @Bean
    OAuthAccessTokenProvider oauthAccessTokenProvider(JsonMapper json, OAuthTokenCache tokenCache, OAuthCallbacks callbacks,
            Clock clock, SecureRandom random, HttpConnections connections) {
        return new OAuthAccessTokenProvider(json, tokenCache, callbacks, OAuthAccessTokenProvider::openBrowser, clock, random,
                OAuthAccessTokenProvider.HTTP_TIMEOUT, connections);
    }

    private static Path userHomeDirectory() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            throw new IllegalStateException("The current user's home directory is unavailable");
        }
        return Path.of(home).resolve(".veridger").resolve("oauth");
    }
}
