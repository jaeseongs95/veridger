// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;

/**
 * The HTTP sessions of the servlet container of a test server, read off Tomcat's session managers: how many it has made
 * since it started. A request that makes a session raises the count even when the session is dropped at once, so a count
 * that stays the same proves that no session was made in between.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ServletSessions {

    /** The number of HTTP sessions that the server of this context has made since it started. */
    public static long created(ApplicationContext context) {
        TomcatWebServer server = (TomcatWebServer) Objects.requireNonNull(
                ((WebServerApplicationContext) context).getWebServer(), "the context runs no web server");
        long created = 0;
        for (Container child : server.getTomcat().getHost().findChildren()) {
            created += ((Context) child).getManager().getSessionCounter();
        }
        return created;
    }
}
