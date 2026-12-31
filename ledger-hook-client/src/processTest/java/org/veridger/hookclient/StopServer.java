// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;

/** A loopback server that takes the request to stop in the place of a resident program and counts how often it was asked. */
final class StopServer implements AutoCloseable {

    private static final Socket NOBODY = bound();

    private final HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();

    /**
     * @param status      what it answers
     * @param afterAnswer what the program does once it answered: it ends, or it goes on
     */
    StopServer(int status, Runnable afterAnswer) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/stop", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.sendResponseHeaders(status, -1);
            }
            afterAnswer.run();
        });
        server.start();
    }

    /** A port of the loopback at which nobody listens, and that no other program can take while this JVM runs. */
    static int closedPort() {
        return NOBODY.getLocalPort();
    }

    /** Bound and never listening. */
    private static Socket bound() {
        Socket socket = new Socket();
        try {
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return socket;
    }

    int port() {
        return server.getAddress().getPort();
    }

    int requests() {
        return requests.get();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
