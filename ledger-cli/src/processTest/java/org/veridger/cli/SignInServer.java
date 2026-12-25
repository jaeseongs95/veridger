// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A server that signs a client in with OAuth and answers no MCP request. */
final class SignInServer implements AutoCloseable {

    static final String ACCESS_TOKEN = "access-token-of-the-sign-in";

    private final HttpServer server;
    private final List<String> tokenRequests = new CopyOnWriteArrayList<>();

    SignInServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0), 0);
        server.createContext("/", this::answer);
        server.start();
    }

    private String origin() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    URI address() {
        return URI.create(origin() + "/mcp");
    }

    /** The forms that asked for a token. */
    List<String> tokenRequests() {
        return List.copyOf(tokenRequests);
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (path.contains("oauth-protected-resource")) {
            answer(exchange, 200, """
                    {"resource":"%1$s","authorization_servers":["%1$s"]}""".formatted(origin()));
        } else if (path.endsWith("oauth-authorization-server")) {
            answer(exchange, 200, """
                    {"issuer":"%1$s","authorization_endpoint":"%1$s/authorize","token_endpoint":"%1$s/token",\
                    "registration_endpoint":"%1$s/register"}""".formatted(origin()));
        } else if ("/register".equals(path)) {
            answer(exchange, 201, "{\"client_id\":\"client-of-the-test\"}");
        } else if ("/token".equals(path)) {
            tokenRequests.add(body);
            answer(exchange, 200, """
                    {"access_token":"%s","token_type":"Bearer","expires_in":3600}""".formatted(ACCESS_TOKEN));
        } else {
            answer(exchange, 500, "{}");
        }
    }

    private static void answer(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
