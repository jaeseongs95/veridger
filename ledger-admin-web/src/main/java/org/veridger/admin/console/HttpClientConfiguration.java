// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.veridger.admin.console.http.McpHealthClient;
import java.net.http.HttpClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.veridger.admin.app.LedgerAdminProperties;

/**
 * The HTTP clients with which the console asks other servers. Each is a bean, so it ends with the application: the request
 * factory of Spring does not close the client that it is given.
 */
@Configuration(proxyBeanMethods = false)
public class HttpClientConfiguration {

    /**
     * The {@link HttpClient} of the health check of the MCP server, with the configured connect timeout over HTTP/1.1. A check
     * that runs when the application stops is ended, not waited for.
     */
    @Bean(name = "mcpHealthHttpClient", destroyMethod = "shutdownNow")
    public static HttpClient mcpHealthHttpClient(LedgerAdminProperties properties) {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.mcp().timeout()).build();
    }

    /** The {@link RestClient} of {@link McpHealthClient} over that client, with the configured read timeout. */
    @Bean("mcpHealthRestClient")
    public static RestClient mcpHealthRestClient(LedgerAdminProperties properties,
            @Qualifier("mcpHealthHttpClient") HttpClient client, RestClient.Builder builder) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(properties.mcp().timeout());
        return builder.requestFactory(factory).build();
    }

    /**
     * The {@link HttpClient} of release checks and artifact downloads. It follows no redirect, so that the release
     * downloader validates every redirect target before it is contacted. A download that runs when the application stops is
     * ended, not waited for.
     */
    @Bean(name = "updateHttpClient", destroyMethod = "shutdownNow")
    public static HttpClient updateHttpClient(LedgerAdminProperties properties) {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(properties.update().timeout()).build();
    }
}
