// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * What test classes of one JVM share beside the database of their context, as the names of their
 * {@link org.junit.jupiter.api.parallel.ResourceLock}: classes that name the same one do not run at the same time. A class that
 * looks at all of something (every row, every file, every servlet session, the output of the JVM) runs
 * {@link org.junit.jupiter.api.parallel.Isolated} instead.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SharedResources {

    /**
     * The start of a server that only one test class uses. It sets up the logging of the JVM again, which drops the appenders that a
     * test has put on a logger, and the servers of these classes are more than should start side by side.
     */
    public static final String SERVER_START = "org.veridger.mcp.server-start";

    /** The notice of changed tools, which goes to every session of the server. */
    public static final String TOOLS_CHANGED = "org.veridger.mcp.tools-changed";
}
