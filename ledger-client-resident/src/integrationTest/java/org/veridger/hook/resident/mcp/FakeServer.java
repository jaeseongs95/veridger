// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.Serial;
import java.net.InetAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.Http2;
import org.springframework.boot.web.server.WebServer;

/**
 * A server of the test in the place of the MCP server: it keeps what it was sent and answers what the test says. It speaks HTTP/2 to
 * a client that asks for it, as the proxy in front of a real server does.
 */
final class FakeServer implements AutoCloseable {

    /** The header with the id of an MCP session. */
    static final String SESSION_HEADER = "Mcp-Session-Id";

    /**
     * One request as it came; the names of the headers have any case. {@code authority} is the host and port it was sent to: the
     * {@code Host} header of HTTP/1.1, the {@code :authority} of HTTP/2, which comes without that header.
     */
    record Received(String method, String path, String protocol, String authority, Map<String, String> headers, byte[] body) {}

    /** What the server does with a request, whose body has been read. */
    @FunctionalInterface
    interface Answer {
        void to(HttpServletRequest request, HttpServletResponse response) throws IOException;
    }

    private final List<Received> received = new CopyOnWriteArrayList<>();
    private volatile Answer answer = (_, _) -> {
    };
    private final WebServer server;

    FakeServer() {
        this(true);
    }

    /**
     * A server that speaks HTTP/1.1 only, for an answer that breaks off: Tomcat ends an answer of HTTP/2 in the regular way, also when
     * its handler has failed in the middle of it, so nobody can tell that it broke off.
     */
    static FakeServer ofHttp1() {
        return new FakeServer(false);
    }

    private FakeServer(boolean speaksHttp2) {
        TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory(0);
        factory.setAddress(InetAddress.getLoopbackAddress());
        Http2 http2 = new Http2();
        http2.setEnabled(speaksHttp2);
        factory.setHttp2(http2);
        server = factory.getWebServer(context -> context.addServlet("everything", new Everything()).addMapping("/"));
        server.start();
    }

    private final class Everything extends HttpServlet {

        @Serial
        private static final long serialVersionUID = 1L;

        @Override
        protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            Collections.list(request.getHeaderNames()).forEach(name -> headers.put(name, request.getHeader(name)));
            received.add(new Received(request.getMethod(), request.getRequestURI(), request.getProtocol(),
                    request.getServerName() + ":" + request.getServerPort(), headers, request.getInputStream().readAllBytes()));
            answer.to(request, response);
        }
    }

    /** The address with this path. */
    URI address(String path) {
        return URI.create("http://127.0.0.1:" + server.getPort() + path);
    }

    /** Forgets what came before and answers in this way from now on. */
    void answers(Answer next) {
        received.clear();
        answer = next;
    }

    /** Ends the answers that are on their way, but takes no connection any more. */
    void takesNoMoreConnections() {
        ((TomcatWebServer) server).getTomcat().getConnector().getProtocolHandler().closeServerSocketGraceful();
    }

    List<Received> received() {
        return List.copyOf(received);
    }

    @Override
    public void close() {
        server.stop();
        server.destroy();
    }
}
