// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.net.http.HttpClient;
import java.time.Duration;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.passkey.PasskeyConfiguration;
import org.veridger.admin.update.UpdateController;
import org.veridger.application.LedgerApplicationConfiguration;
import org.veridger.database.driver.DriverRegisteredCondition;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

/**
 * The console: the ledger services and the pages that read and change the ledger. It exists only when
 * {@link DriverRegisteredCondition} holds; otherwise none of its beans (and no DataSource) is created.
 *
 * <p>The scan has the {@link TypeExcludeFilter} that {@code @SpringBootApplication} puts on its own scan: it is the extension
 * point of Spring Boot, and the beans of the context (and the filters of Spring Boot's test support) decide what it leaves
 * out; without such a bean, as in a deployment, it leaves out nothing. The product has no switch of its own for it.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(DriverRegisteredCondition.class)
@EnableScheduling
@EnableConfigurationProperties({GrantsUiProperties.class, AdminSessionProperties.class, OAuthUiProperties.class})
@Import({LedgerApplicationConfiguration.class, PasskeyConfiguration.class})
@ComponentScan(basePackageClasses = {ConsoleConfiguration.class, UpdateController.class}, excludeFilters = @ComponentScan.Filter(
        type = FilterType.CUSTOM, classes = TypeExcludeFilter.class))
public class ConsoleConfiguration {

    /**
     * Shared {@link RestClient} bean for {@link McpHealthClient}, configured once with the configured connect and read
     * timeouts over HTTP/1.1.
     */
    @Bean("mcpHealthRestClient")
    public static RestClient mcpHealthRestClient(LedgerAdminProperties properties, RestClient.Builder builder) {
        Duration timeout = properties.mcp().timeout();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        return builder.requestFactory(factory).build();
    }

    /**
     * Shared {@link RestClient} bean for release checks and artifact downloads. Redirects are disabled so every redirect
     * hop can be validated against the configured download-host allowlist before following it.
     */
    @Bean("updateRestClient")
    public static RestClient updateRestClient(LedgerAdminProperties properties, RestClient.Builder builder) {
        Duration timeout = properties.update().timeout();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                        .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        return builder.requestFactory(factory).build();
    }
}
