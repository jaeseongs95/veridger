// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.net.http.HttpClient;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.support.HttpRequestHandlerServlet;
import org.veridger.client.HttpConnections;
import org.veridger.client.attachment.TransferConfiguration;
import org.veridger.hookclient.ResidentClient;

/** What the MCP address of the agents needs besides its own classes. */
@Configuration(proxyBeanMethods = false)
@Import(TransferConfiguration.class)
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
     * What sends a request to the server. A redirect is an answer like any other, so the token goes to the saved server only; the body
     * stays as the server has packed it. There is no limit of time: the server decides how long a call or a stream of events takes.
     */
    @Bean
    @Lazy
    RestClient serverClient(RestClient.Builder builder) {
        return builder.requestFactory(ClientHttpRequestFactoryBuilder.jdk()
                .withCustomizer(factory -> factory.enableCompression(false))
                .build(HttpClientSettings.defaults().withRedirects(HttpRedirects.DONT_FOLLOW))).build();
    }

    /** The client of the transfers of the file tools, apart from {@link #serverClient}: the signed ticket is its only credential. */
    @Bean
    @Lazy
    HttpClient transferClient() {
        return HttpConnections.clientOfThisProcess();
    }
}
