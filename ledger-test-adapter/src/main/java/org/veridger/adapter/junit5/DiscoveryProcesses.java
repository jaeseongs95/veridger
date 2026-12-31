// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Which of the processes that are listed as descendants of the discovery are its own. Windows keeps the id of an ended parent on
 * its children and gives that id to a new process, so the list alone may name processes of somebody else.
 *
 * @param discovery the process id of the discovery
 * @param started when the discovery started; no process is its own when that is not known
 * @param protectedPids the processes that are never ended
 */
record DiscoveryProcesses(long discovery, @Nullable Instant started, Set<Long> protectedPids) {

    /** Protects the current process and every live ancestor of it. */
    static DiscoveryProcesses of(long discovery, @Nullable Instant started) {
        Set<Long> pids = new HashSet<>();
        Optional<ProcessHandle> current = Optional.of(ProcessHandle.current());
        while (current.isPresent() && pids.add(current.orElseThrow().pid())) {
            current = current.orElseThrow().parent();
        }
        return new DiscoveryProcesses(discovery, started, Set.copyOf(pids));
    }

    /**
     * Whether {@code candidate} is not protected, started after the discovery and before its parent was seen to have ended, and
     * has no live ancestor below the discovery that is protected or older than the discovery.
     */
    boolean holds(ProcessHandle candidate, Instant parentSeenEnded) {
        Instant since = started;
        if (since == null || protectedPids.contains(candidate.pid())) {
            return false;
        }
        if (candidate.info().startInstant().filter(at -> !at.isBefore(since) && !at.isAfter(parentSeenEnded)).isEmpty()) {
            return false;
        }
        Set<Long> seen = new HashSet<>();
        seen.add(candidate.pid());
        Optional<ProcessHandle> ancestor = candidate.parent();
        while (ancestor.isPresent()) {
            ProcessHandle current = ancestor.orElseThrow();
            if (current.pid() == discovery) {
                return true;
            }
            if (!seen.add(current.pid()) || protectedPids.contains(current.pid())
                    || current.info().startInstant().filter(at -> at.isBefore(since)).isPresent()) {
                return false;
            }
            ancestor = current.parent();
        }
        return true;
    }
}
