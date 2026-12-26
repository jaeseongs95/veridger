// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.support;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.veridger.attestation.ProductVersion;
import tools.jackson.databind.json.JsonMapper;

/**
 * A real MCP server for the {@code mcp-check} tests: the MCP Java SDK server over Streamable HTTP at {@code /mcp}, served by the
 * embedded Tomcat of Spring Boot on a free port of the loopback address, in this process. It speaks the protocol the product server speaks
 * (the same SDK, the same transport) and lists the tools it is given; a servlet filter answers 401 to every request that does
 * not carry the bearer token. The tool handlers are never called by {@code mcp-check}. Tomcat is a library of the integration
 * tests only: the shipped command line jar holds no servlet class (CLI-002 reads the jar).
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class McpTestServer implements AutoCloseable {

    private static final String ENDPOINT = "/mcp";

    private final ConfigurableApplicationContext application;
    private final McpSyncServer server;

    /**
     * Starts a server that lists these tools and accepts this bearer token.
     */
    public static McpTestServer start(String bearer, List<String> toolNames) {
        return start(bearer, specification -> {
            for (String name : toolNames) {
                Tool tool = Tool.builder(name, Map.of("type", "object")).description("test tool " + name).build();
                specification.toolCall(tool, (_, _) -> CallToolResult.builder().addTextContent("ok").build());
            }
        });
    }

    /** Starts a server with caller-supplied tool handlers. */
    public static McpTestServer start(String bearer, Consumer<McpServer.StreamableSyncSpecification> tools) {
        HttpServletStreamableServerTransportProvider transport = HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(JsonMapper.builder().build())).mcpEndpoint(ENDPOINT).build();
        McpServer.StreamableSyncSpecification specification = McpServer.sync(transport);
        specification.serverInfo("ledger-test", ProductVersion.current().text()).immediateExecution(true)
                .validateToolInputs(false);
        tools.accept(specification);
        McpSyncServer server = specification.build();

        ConfigurableApplicationContext application = new SpringApplicationBuilder(WebServer.class).web(WebApplicationType.SERVLET)
                .initializers((GenericApplicationContext context) -> {
                    context.registerBean("mcp", ServletRegistrationBean.class,
                            () -> new ServletRegistrationBean<>(transport, ENDPOINT));
                    context.registerBean("bearer", Filter.class, () -> bearerFilter(bearer));
                })
                // a name that no settings file has
                .run("--spring.config.name=mcp-test-server", "--server.address=127.0.0.1", "--server.port=0",
                        "--spring.main.banner-mode=off");
        return new McpTestServer(application, server);
    }

    /** The embedded Tomcat of Spring Boot and nothing else. */
    @SpringBootConfiguration(proxyBeanMethods = false)
    @ImportAutoConfiguration(TomcatServletWebServerAutoConfiguration.class)
    static class WebServer {}

    /** The filter of the test server: 401 unless the request carries exactly {@code Authorization: Bearer <token>}. */
    private static Filter bearerFilter(String bearer) {
        byte[] expected = bearer.getBytes(StandardCharsets.UTF_8);
        return (request, response, chain) -> {
            String header = ((jakarta.servlet.http.HttpServletRequest) request).getHeader("Authorization");
            boolean accepted = header != null && header.startsWith("Bearer ")
                    && MessageDigest.isEqual(expected, header.substring("Bearer ".length()).getBytes(StandardCharsets.UTF_8));
            if (accepted) {
                chain.doFilter(request, response);
            } else {
                HttpServletResponse denied = (HttpServletResponse) response;
                denied.setHeader("WWW-Authenticate", "Bearer");
                denied.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            }
        };
    }

    /** The URL of the MCP endpoint of this server. */
    public String url() {
        return "http://127.0.0.1:" + application.getEnvironment().getRequiredProperty("local.server.port") + ENDPOINT;
    }

    @Override
    public void close() {
        server.close();
        application.close();
    }
}
