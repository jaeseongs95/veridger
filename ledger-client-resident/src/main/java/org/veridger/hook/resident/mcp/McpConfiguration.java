// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.net.http.HttpClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.boot.http.client.JdkHttpClientBuilder;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.support.HttpRequestHandlerServlet;
import org.veridger.client.attachment.TransferClientConfiguration;
import org.veridger.client.attachment.TransferConfiguration;
import org.veridger.hookclient.ResidentClient;

/** What the MCP address of the agents needs besides its own classes. */
@Configuration(proxyBeanMethods = false)
@Import({ TransferConfiguration.class, TransferClientConfiguration.class })
class McpConfiguration {

    /**
     * The servlet of the MCP address. It finds {@link McpAddress} by its own name, which is therefore the name of that bean. The bean
     * has a type without parameters, because the code that Spring generates for it at build time names the type without them.
     */
    @Bean
    ServletContextInitializer mcpServlet() {
        ServletRegistrationBean<HttpRequestHandlerServlet> servlet =
                new ServletRegistrationBean<>(new HttpRequestHandlerServlet(), ResidentClient.MCP_PATH);
        servlet.setName("mcpAddress");
        return servlet;
    }

    /**
     * The HTTP client of the requests to the server. A redirect is an answer like any other, so the token goes to the saved server
     * only. The end of the program does not wait for an answer. It is for {@link #serverClient} alone: the transfers have a client
     * of their own.
     */
    @Bean(destroyMethod = "shutdownNow", defaultCandidate = false)
    @Lazy
    HttpClient serverHttpClient() {
        return new JdkHttpClientBuilder().build(HttpClientSettings.defaults().withRedirects(HttpRedirects.DONT_FOLLOW));
    }

    /**
     * What sends a request to the server. The body stays as the server has packed it. There is no limit of time: the server
     * decides how long a call or a stream of events takes.
     */
    @Bean
    @Lazy
    RestClient serverClient(RestClient.Builder builder, @Qualifier("serverHttpClient") HttpClient http) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.enableCompression(false);
        return builder.requestFactory(factory).build();
    }
}
