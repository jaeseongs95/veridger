// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.web;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

/**
 * A server listens on loopback ({@code 127.0.0.1}) only, and nothing can change that: it is set on the web server factory in
 * code, after every setting has been applied ({@link Ordered#LOWEST_PRECEDENCE}), so {@code server.address} in a settings file, on the
 * command line or in the environment has no effect. The personal edition is one person on their own computer or server; reaching a
 * server from outside is a reverse proxy and a certificate of the operator's choosing, on the same host, which connects to this
 * address. The actuator shares the port of the server: a port of its own is refused at the start.
 *
 * <p>Each server makes its own component of this class and names the refusal in its own terms: this module names no type of the
 * product.
 */
@RequiredArgsConstructor
public abstract class LoopbackListener implements WebServerFactoryCustomizer<ConfigurableWebServerFactory>, Ordered {

    private final Environment environment;

    @Override
    public void customize(ConfigurableWebServerFactory factory) {
        requireOnePort();
        factory.setAddress(loopback());
    }

    /**
     * The actuator ({@code /healthz}) is served on the one port of the server. A port of its own ({@code management.server.port} other
     * than {@code server.port}) would be a second listener that this customizer does not cover (the management server is a child
     * context that does not take it), so the start is refused. {@code -1}, which turns the management endpoints off, listens on
     * nothing and is accepted. {@code 0} asks for a free port, another one than the server gets, also when the server asks for a free
     * port itself.
     */
    private void requireOnePort() {
        Integer management = environment.getProperty("management.server.port", Integer.class);
        Integer server = environment.getProperty("server.port", Integer.class, 8080);
        if (management != null && management >= 0 && (management == 0 || !Objects.equals(management, server))) {
            throw separateManagementPort(String.valueOf(management), String.valueOf(server));
        }
    }

    /** The refusal of a start whose actuator would listen on a port of its own. */
    protected abstract RuntimeException separateManagementPort(String management, String server);

    /** The address a server listens on: {@code 127.0.0.1}. */
    protected static InetAddress loopback() {
        try {
            return InetAddress.getByAddress("localhost", new byte[] {127, 0, 0, 1});
        } catch (UnknownHostException e) {
            // a four-byte address is always valid
            throw new IllegalStateException("The loopback address has four bytes", e);
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
