// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.function.UnaryOperator;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.veridger.commandline.ProcessUser;
import org.veridger.files.FileProtection;
import org.veridger.files.WellKnownAccounts;

/** The token cache and the sign-in as a container assembles them, with the JSON mapper of Spring Boot. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class SignInTestBeans {

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(JacksonAutoConfiguration.class)
    static class Json {
    }

    /** The cache in this folder, as this user. */
    static OAuthTokenCache cache(ProcessUser user, Path directory, UnaryOperator<FileProtection> protectionOf) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(Json.class);
            context.registerBean(OAuthTokenCache.class, user, directory, WellKnownAccounts.host(), protectionOf,
                    OAuthTokenCache.LOCK_WAIT);
            context.refresh();
            return context.getBean(OAuthTokenCache.class);
        }
    }

    static OAuthAccessTokenProvider provider(OAuthTokenCache cache, OAuthCallbacks callbacks,
            OAuthAccessTokenProvider.AuthorizationBrowser browser, Clock clock, Duration requestTime, HttpClient http) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(Json.class);
            context.registerBean(OAuthAccessTokenProvider.class, cache, callbacks, browser, clock, new SecureRandom(),
                    requestTime, http, OAuthConfiguration.tokenRequests());
            context.refresh();
            return context.getBean(OAuthAccessTokenProvider.class);
        }
    }
}
