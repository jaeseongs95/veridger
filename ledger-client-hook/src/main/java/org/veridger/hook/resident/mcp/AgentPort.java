// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.net.BindException;
import java.net.Inet4Address;
import org.apache.catalina.Service;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Component;

/**
 * Opens the port that the agents of this PC send their MCP requests to: one more connector of the web server that runs. The port of
 * the hook calls is another one of every start; the one of the agents stands in their settings, so it stays the same.
 */
@Component
public final class AgentPort implements ApplicationListener<WebServerInitializedEvent> {

    /** The loopback address: no other computer reaches it. */
    static final String HOST = "127.0.0.1";
    /**
     * The port when {@code connect} names none. It lies below the ranges that the operating systems give out for a while (Linux from
     * 32768, Windows from 49152), where another connection or a reservation can have the port after the next start of the PC.
     */
    static final int DEFAULT_PORT = 18765;

    /** The web server of the program; none before it has started. */
    private volatile @Nullable TomcatWebServer webServer;

    @Override
    public void onApplicationEvent(WebServerInitializedEvent started) {
        if (started.getWebServer() instanceof TomcatWebServer tomcat) {
            webServer = tomcat;
        }
    }

    /**
     * Opens the port.
     *
     * @throws BindException if this program cannot have the port; the message names the port and the reason of the operating system
     */
    Opened open(int port) throws BindException {
        TomcatWebServer running = webServer;
        if (running == null) {
            throw new IllegalStateException("the web server of the program has not started");
        }
        Http11NioProtocol protocol = new Http11NioProtocol();
        protocol.setAddress(Inet4Address.ofLiteral(HOST));
        protocol.setPort(port);
        // the virtual threads of the connector of Spring Boot
        protocol.setExecutor(running.getTomcat().getConnector().getProtocolHandler().getExecutor());
        Connector connector = new Connector(protocol);
        // bound by its start and released by its stop
        connector.setProperty("bindOnInit", "false");
        // a connector that cannot start says so instead of writing it to the log
        connector.setThrowOnFailure(true);
        Service service = running.getTomcat().getService();
        try {
            service.addConnector(connector);
        } catch (IllegalArgumentException notStarted) {
            service.removeConnector(connector);
            BindException refused = new BindException("port " + port + " of " + HOST + " cannot be opened: "
                    + NestedExceptionUtils.getMostSpecificCause(notStarted).getMessage());
            refused.initCause(notStarted);
            throw refused;
        }
        return new Opened(service, connector, port);
    }

    /** The port while it is open. */
    record Opened(Service service, Connector connector, int port) implements AutoCloseable {

        /** Gives the port back. */
        @Override
        public void close() {
            service.removeConnector(connector);
        }
    }
}
