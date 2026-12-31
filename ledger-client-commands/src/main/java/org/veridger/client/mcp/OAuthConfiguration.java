// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import org.springframework.web.client.RestClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.http.converter.FormHttpMessageConverter;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.function.UnaryOperator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.veridger.client.ClientCommands;
import org.veridger.client.ClientProcessConfiguration;
import org.veridger.commandline.ProcessUser;
import org.veridger.files.WellKnownAccounts;
import tools.jackson.databind.json.JsonMapper;

/** The sign-in of the commands: the credentials are kept in the home folder of the user, whose browser is opened. */
@Configuration(proxyBeanMethods = false)
@Import(ClientProcessConfiguration.class)
class OAuthConfiguration {

    @Bean
    OAuthTokenCache oauthTokenCache(JsonMapper json, ProcessUser processUser) {
        return new OAuthTokenCache(json, processUser, userHomeDirectory(), WellKnownAccounts.host(), UnaryOperator.identity(),
                OAuthTokenCache.LOCK_WAIT);
    }

    /** The sign-ins that wait for the browser; the program that runs the commands says on which port it serves their address. */
    @Bean
    OAuthCallbacks oauthCallbacks(Environment environment) {
        return new OAuthCallbacks(() -> environment.getRequiredProperty(ClientCommands.CALLBACK_PORT, Integer.class));
    }

    /** What the state and the code verifier of a sign-in are made of; a {@code @Bean} method because it is a class of the JDK. */
    @Bean
    SecureRandom secureRandom() {
        return new SecureRandom();
    }

    @Bean
    OAuthAccessTokenProvider oauthAccessTokenProvider(JsonMapper json, OAuthTokenCache tokenCache, OAuthCallbacks callbacks,
            Clock clock, SecureRandom random, HttpClient httpClient) {
        return new OAuthAccessTokenProvider(json, tokenCache, callbacks, OAuthAccessTokenProvider::openBrowser, clock, random,
                OAuthAccessTokenProvider.HTTP_TIMEOUT, httpClient, tokenRequests());
    }

    /**
     * The token requests of OAuth: a form in, a token response or an OAuth error out. Not a bean: a {@code RestClient.Builder}
     * bean would stand in for the builder of Spring Boot, which other clients of a program use.
     */
    static RestClient.Builder tokenRequests() {
        return RestClient.builder()
                .configureMessageConverters(converters -> converters.disableDefaults()
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler());
    }

    private static Path userHomeDirectory() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            throw new IllegalStateException("The current user's home directory is unavailable");
        }
        return Path.of(home).resolve(".veridger").resolve("oauth");
    }
}
