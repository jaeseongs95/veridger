// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** What the browser of the script tests tells about a page that does not load, against a server of the test. */
@VeridgerKind("INT")
class DevToolsBrowserTest {

    private static final byte[] PAGE = "<!DOCTYPE html><html lang=\"en\"><head><title>Page</title></head><body><p>text</p></body></html>"
            .getBytes(StandardCharsets.UTF_8);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9790")
    @Test
    @DisplayName("a page that is refused, fails or breaks off is told with its reason, not as a browser without an answer; an "
            + "opened address the server does not know shows its page")
    void aPageThatDoesNotLoadIsToldWithItsReason(@TempDir Path work) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/ok", exchange -> answer(exchange, 200, PAGE.length));
        server.createContext("/missing", exchange -> answer(exchange, 404, PAGE.length));
        server.createContext("/fault", exchange -> answer(exchange, 500, PAGE.length));
        server.createContext("/broken", exchange -> answer(exchange, 200, PAGE.length + 1000));
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try (DevToolsBrowser browser = DevToolsBrowser.start(work, 1280, 800)) {
            browser.open(base + "/ok");
            assertThatIllegalStateException().isThrownBy(() -> browser.submit("location.assign(\"/fault\")"))
                    .withMessage("the page did not load: HTTP 500 for " + base + "/fault");
            browser.open(base + "/ok");
            assertThatIllegalStateException().isThrownBy(() -> browser.submit("location.assign(\"/missing\")"))
                    .withMessage("the page did not load: HTTP 404 for " + base + "/missing");
            browser.open(base + "/ok");
            assertThatIllegalStateException().isThrownBy(() -> browser.submit("location.assign(\"/broken\")"))
                    .withMessageStartingWith("the page did not load: net::ERR_").withMessageEndingWith(base + "/broken");
            assertThatIllegalStateException().isThrownBy(() -> browser.open(base + "/fault"))
                    .withMessageContaining("HTTP 500");

            browser.open(base + "/missing");
            assertThat(browser.evaluate("document.title").asString()).isEqualTo("Page");
            browser.submit("location.assign(\"/ok\")");
            assertThat(browser.evaluate("location.pathname").asString()).isEqualTo("/ok");
        } finally {
            server.stop(0);
        }
    }

    /** Answers with the page and the length {@code announced}; a greater length than the page has breaks the answer off. */
    private static void answer(HttpExchange exchange, int status, int announced) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(status, announced);
            exchange.getResponseBody().write(PAGE);
            exchange.getResponseBody().flush();
        }
    }
}
