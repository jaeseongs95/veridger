// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.browser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;

/** What the browser of the script tests tells about a page that does not load or a connection that ends. */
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10672")
    @Test
    @DisplayName("a call that waits for a page fails at once, with the reason, when the browser closes the connection to it, not "
            + "as a browser without an answer after the limit of a call")
    void aCallFailsAtOnceWhenTheConnectionCloses(@TempDir Path work) throws Exception {
        try (DevToolsBrowser browser = DevToolsBrowser.start(work, 1280, 800)) {
            DevToolsBrowser page = browser.page(800, 600);
            FutureTask<JsonNode> waiting = new FutureTask<>(
                    () -> page.evaluate("window.asked = true, new Promise(() => {})"));
            Thread.ofVirtual().start(waiting);
            page.until("window.asked === true");

            page.close();

            assertThatThrownBy(waiting::get).cause().isInstanceOf(IllegalStateException.class)
                    .hasMessage("the browser closed the connection");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10673")
    @Test
    @DisplayName("waiting for something a page does not draw tells the uncaught exception of its script and the script that did "
            + "not load")
    void aWaitThatFailsTellsWhatWentWrongInThePage(@TempDir Path work) throws Exception {
        byte[] broken = ("<!DOCTYPE html><html lang=\"en\"><head><title>Page</title></head><body>"
                + "<script src=\"/gone.js\"></script><script>throw new Error(\"the app broke\")</script></body></html>")
                .getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                boolean page = "/".equals(exchange.getRequestURI().getPath());
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(page ? 200 : 404, page ? broken.length : -1);
                if (page) {
                    exchange.getResponseBody().write(broken);
                }
            }
        });
        server.start();
        try (DevToolsBrowser browser = DevToolsBrowser.start(work, 1280, 800)) {
            browser.open("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            // what is asked for never comes, so a short bound tells the same as a long one
            assertThatIllegalStateException().isThrownBy(() -> browser.until("document.getElementById('app')", Duration.ofMillis(100)))
                    .withMessageContaining("did not come").withMessageContaining("the app broke").withMessageContaining("404");
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10820")
    @Test
    @DisplayName("a document that is left for an opened address asks the server for nothing more, and the opened one asks as it likes")
    void aDocumentThatIsLeftAsksForNothingMore(@TempDir Path work) throws Exception {
        List<String> asked = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            asked.add(exchange.getRequestURI().getPath());
            answer(exchange, "text/html; charset=utf-8", """
                    <!DOCTYPE html><html lang="en"><head><title>Page</title></head><body><script>
                    const ask = (when) => {
                      const request = new XMLHttpRequest();
                      request.open("GET", when + "-request");
                      request.send();
                      return fetch(when + "-fetch");
                    };
                    addEventListener("beforeunload", () => ask("/left"));
                    window.ask = ask;
                    </script></body></html>""");
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try (DevToolsBrowser browser = DevToolsBrowser.start(work, 1280, 800)) {
            browser.open(base + "/first");
            browser.open(base + "/second");
            browser.evaluate("ask(\"/opened\").then(() => true)");
            browser.settleRequests();

            assertThat(asked).contains("/first", "/second", "/opened-request", "/opened-fetch")
                    .doesNotContain("/left-request", "/left-fetch");
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10821")
    @Test
    @DisplayName("a worker, which the emulation of a page does not reach, has the same browser name as a page of a desktop")
    void aWorkerHasTheNameOfTheEmulatedDesktop(@TempDir Path work) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> answer(exchange, 200, PAGE.length));
        server.createContext("/worker.js", exchange -> answer(exchange, "text/javascript",
                "onconnect = (event) => event.ports[0].postMessage(navigator.userAgent);"));
        server.start();
        try (DevToolsBrowser browser = DevToolsBrowser.start(work, 1280, 800)) {
            browser.open("http://127.0.0.1:" + server.getAddress().getPort() + "/", 1280, 800, DevToolsBrowser.Device.DESKTOP);

            String worker = browser.evaluate("new Promise((done) => { new SharedWorker(\"/worker.js\").port.onmessage = "
                    + "(event) => done(event.data); })").asString();

            assertThat(worker).isEqualTo(browser.evaluate("navigator.userAgent").asString());
        } finally {
            server.stop(0);
        }
    }

    private static void answer(HttpExchange exchange, String type, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.getResponseHeaders().add("Content-Type", type);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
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
