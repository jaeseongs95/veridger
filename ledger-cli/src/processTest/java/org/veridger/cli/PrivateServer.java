// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.jks.JksSslStoreBundle;
import org.springframework.boot.ssl.jks.JksSslStoreDetails;
import org.veridger.testing.ChildProcesses;

/** A server at {@code https://localhost} whose certificate nobody knows. It refuses every request (401) and keeps its path. */
final class PrivateServer implements AutoCloseable {

    static final String PASSWORD = "store-password-of-the-test";

    private final HttpsServer server;
    private final List<String> paths = new CopyOnWriteArrayList<>();

    /** Writes the key and the certificate of the server to {@code store}, which a client that trusts it can use as well. */
    PrivateServer(Path store) throws IOException, InterruptedException {
        try (ChildProcesses children = new ChildProcesses()) {
            Process keytool = children.start(
                    new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair",
                "-alias", "server", "-keyalg", "EC", "-dname", "CN=localhost", "-ext", "san=dns:localhost", "-storetype", "PKCS12",
                "-storepass", PASSWORD, "-keystore", store.getFileName().toString()).directory(store.getParent().toFile())
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD));
            assertThat(keytool.waitFor(120, TimeUnit.SECONDS)).as("keytool ends").isTrue();
            assertThat(keytool.exitValue()).as("the exit code of keytool").isZero();
        }
        server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(SslBundle.of(new JksSslStoreBundle(
                JksSslStoreDetails.forLocation(store.toUri().toString()).withPassword(PASSWORD), null)).createSslContext()));
        server.createContext("/", this::refuse);
        server.start();
    }

    private void refuse(HttpExchange exchange) throws IOException {
        try (exchange) {
            paths.add(exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(401, -1);
        }
    }

    /** {@code localhost:port} */
    String authority() {
        return "localhost:" + server.getAddress().getPort();
    }

    /** The paths of the requests that have come since the last look. */
    List<String> newPaths() {
        List<String> seen = List.copyOf(paths);
        paths.clear();
        return seen;
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /** A proxy that takes one connection, keeps what it is asked for and refuses it. */
    static final class RefusingProxy implements AutoCloseable {

        private final ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        private final CompletableFuture<String> asked = new CompletableFuture<>();

        RefusingProxy() throws IOException {
            Thread.ofVirtual().start(this::refuse);
        }

        private void refuse() {
            try (Socket client = socket.accept();
                    BufferedReader request = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))) {
                asked.complete(request.readLine());
                client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            } catch (IOException ended) {
                asked.completeExceptionally(ended);
            }
        }

        int port() {
            return socket.getLocalPort();
        }

        /** The first line of the request. */
        String asked() throws Exception {
            return asked.get(60, TimeUnit.SECONDS);
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
