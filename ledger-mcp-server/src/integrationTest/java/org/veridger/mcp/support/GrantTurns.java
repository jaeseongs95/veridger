// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lets the scenarios of one test context grant scopes to the same author one after the other. The first grant of an author opens
 * its session, and of two first grants at the same moment the server refuses one (DUPLICATE_KEY, the owner sends it again), so two
 * classes that start together would fail in their preparation.
 */
public final class GrantTurns {

    private final Map<String, Object> turns = new ConcurrentHashMap<>();

    void run(String author, Runnable grant) {
        synchronized (turns.computeIfAbsent(author, _ -> new Object())) {
            grant.run();
        }
    }
}
