// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the size check on every endpoint that reads a JSON body: the MCP endpoint, the public {@code /oauth/*}
 * endpoints and the CI API ({@code /api/ci/*}), after the security chain (so unauthenticated probe endpoints such as
 * {@code /healthz} never buffer chunked request bodies). The endpoints whose body arrives before the caller is known keep the
 * configured limit ({@link PublicRequestSizeFilter}); only the MCP endpoint, whose security chain has authenticated the caller
 * by then, has a limit raised for large manifests ({@link RequestSizeFilter}).
 * The file transfers have limits of their own per chunk. The OAuth endpoints answer inside their
 * security chain, so their gate runs the same size filter there; the container then skips it for that request.
 */
@Configuration(proxyBeanMethods = false)
public class McpWebConfiguration {

    /** The servlet URL pattern of the CI API, every path below {@code /api/ci/}. */
    static final String CI_API_PATTERN = "/api/ci/*";

    /**
     * The check of the OAuth endpoints and the CI API. The controllers of the CI API check the bearer token themselves, after
     * the body has been read.
     */
    @Bean
    FilterRegistrationBean<PublicRequestSizeFilter> publicRequestSizeFilterRegistration(PublicRequestSizeFilter filter) {
        FilterRegistrationBean<PublicRequestSizeFilter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/oauth/*", CI_API_PATTERN);
        registration.setOrder(SecurityFilterProperties.DEFAULT_FILTER_ORDER + 1);
        return registration;
    }

    /**
     * A {@code @Bean} method because a registration bean is the Spring Boot type that puts a filter into the servlet
     * container at a URL pattern and an order, and it is built from values (the pattern and the order), not injected: the
     * filter itself is the component {@link RequestSizeFilter}.
     */
    @Bean
    FilterRegistrationBean<RequestSizeFilter> requestSizeFilterRegistration(RequestSizeFilter filter,
            McpServerStreamableHttpProperties streamableProperties) {
        FilterRegistrationBean<RequestSizeFilter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns(streamableProperties.getMcpEndpoint());
        registration.setOrder(SecurityFilterProperties.DEFAULT_FILTER_ORDER + 1);
        return registration;
    }
}
