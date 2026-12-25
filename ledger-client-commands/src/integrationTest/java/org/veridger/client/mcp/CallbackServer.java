// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/** The web server of the client program for the tests of a sign-in: it hands every request to the redirect address to the sign-ins. */
final class CallbackServer implements BeforeEachCallback, AfterEachCallback {

    private @Nullable HttpServer server;
    private @Nullable ExecutorService threads;
    private final OAuthCallbacks callbacks = new OAuthCallbacks(() -> running().getAddress().getPort());

    OAuthCallbacks callbacks() {
        return callbacks;
    }

    private HttpServer running() {
        return Objects.requireNonNull(server, "the server runs during a test");
    }

    @Override
    public void beforeEach(ExtensionContext context) throws IOException {
        HttpServer started = HttpServer.create(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0), 0);
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        started.setExecutor(executor);
        started.createContext(OAuthCallbacks.PATH, this::answer);
        started.start();
        server = started;
        threads = executor;
    }

    private void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            OAuthCallbacks.Answer answer = callbacks.receive(exchange.getRequestMethod(), exchange.getRequestURI().getRawQuery())
                    .orElseGet(() -> new OAuthCallbacks.Answer(404, "no sign-in waits"));
            if (answer.status() == 405) {
                exchange.getResponseHeaders().set("Allow", "GET");
            }
            byte[] text = answer.text().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer.status(), text.length);
            exchange.getResponseBody().write(text);
        }
    }

    @Override
    public void afterEach(ExtensionContext context) {
        running().stop(0);
        Objects.requireNonNull(threads).close();
    }
}
