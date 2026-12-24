// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionIdListener;
import jakarta.servlet.http.HttpSessionListener;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** Keeps the sessions the container creates, so that a test can shorten the life of one. */
public final class CaughtSessions implements HttpSessionListener, HttpSessionIdListener {

    private final Map<String, HttpSession> sessions = new ConcurrentHashMap<>();

    @Override
    public void sessionCreated(HttpSessionEvent event) {
        sessions.put(event.getSession().getId(), event.getSession());
    }

    @Override
    public void sessionIdChanged(HttpSessionEvent event, String oldSessionId) {
        sessions.remove(oldSessionId);
        sessions.put(event.getSession().getId(), event.getSession());
    }

    @Override
    public void sessionDestroyed(HttpSessionEvent event) {
        sessions.remove(event.getSession().getId());
    }

    /** The live session of this id. */
    public HttpSession session(String id) {
        return Objects.requireNonNull(sessions.get(id), "the container has a live session of this id");
    }

    /**
     * Registers the listener. It is a class of this package and not of the test that reads the sessions: Spring adds a
     * configuration nested in a test class to the context of that class, which then has a context of its own.
     */
    @TestConfiguration(proxyBeanMethods = false)
    public static class Configuration {

        @Bean
        CaughtSessions caughtSessions() {
            return new CaughtSessions();
        }
    }
}
