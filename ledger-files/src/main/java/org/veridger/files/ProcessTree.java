// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Processes and what they started, and the one way this product ends them: read the tree, ask or kill, wait, and read the
 * children of each process that has ended until a round finds no new one. Not safe for use by several threads at once.
 *
 * <p>A child may be started after the tree was read and before its parent is killed. Where a child keeps the id of its parent
 * after the parent has ended (Windows), reading the ended parent finds it. Where the system hands such a child to another
 * process (POSIX), it is no child of anything known any more: what a parent starts in that last moment is not found there, nor
 * is what a process started whose parent ended before the tree was read.
 *
 * <p>The system gives the id of an ended process to a new one. So a child counts only when it started within the lifetime of
 * its parent, and the current process and its ancestors never count.
 */
public final class ProcessTree {

    /** A tree that still starts processes after this many rounds of killing is given up. */
    private static final int ROUNDS = 100;

    private final Supplier<Instant> clock;
    private final Set<Long> protectedPids;
    /** Each process with the moment it was seen to end, in the order they were added. */
    private final Map<ProcessHandle, CompletableFuture<Instant>> ends = new LinkedHashMap<>();
    private final Map<ProcessHandle, Optional<Instant>> starts = new HashMap<>();
    /** The processes that this program started itself, which can be waited for until they are gone with their handles. */
    private final Map<ProcessHandle, Process> started = new LinkedHashMap<>();

    /** The clock is read when a process is reported to have ended, by the thread that reports it. */
    ProcessTree(Supplier<Instant> clock, Set<Long> protectedPids) {
        this.clock = clock;
        this.protectedPids = protectedPids;
    }

    /** An empty tree. */
    public static ProcessTree empty() {
        return new ProcessTree(Instant::now, currentAndAncestors());
    }

    /** The tree of a process that this program started. */
    public static ProcessTree of(Process process) {
        ProcessTree tree = empty();
        tree.add(process);
        return tree;
    }

    /** The current process and every live ancestor of it. */
    static Set<Long> currentAndAncestors() {
        Set<Long> pids = new HashSet<>();
        Optional<ProcessHandle> current = Optional.of(ProcessHandle.current());
        while (current.isPresent() && pids.add(current.orElseThrow().pid())) {
            current = current.orElseThrow().parent();
        }
        return Set.copyOf(pids);
    }

    /** Adds a process that this program started. */
    public void add(Process process) {
        ProcessHandle handle = process.toHandle();
        started.put(handle, process);
        add(handle);
    }

    /** Adds a process (once), records its start while it is known, and starts watching for its end. */
    public void add(ProcessHandle handle) {
        ends.computeIfAbsent(handle, added -> {
            starts.put(added, added.info().startInstant());
            return added.onExit().thenApply(_ -> clock.get());
        });
    }

    /** The processes in the order they were added. */
    public List<ProcessHandle> handles() {
        return List.copyOf(ends.keySet());
    }

    /** Adds what the running processes of the tree have started by now. */
    public void look() {
        Set<ProcessHandle> seen = new HashSet<>();
        for (ProcessHandle member : handles()) {
            // what a process above has listed is not asked again: each question reads every process of the system
            if (!seen.contains(member) && isLive(member)) {
                adopt(member, null, seen);
            }
        }
    }

    /** Adds the descendants of {@code owner} that are its own, and notes every listed one in {@code seen}. */
    private List<ProcessHandle> adopt(ProcessHandle owner, @Nullable Instant ended, Set<ProcessHandle> seen) {
        Optional<Instant> ownerStart = starts.getOrDefault(owner, Optional.empty());
        if (ownerStart.isEmpty()) {
            return List.of();
        }
        Instant since = ownerStart.orElseThrow();
        List<ProcessHandle> added = new ArrayList<>();
        owner.descendants().forEach(child -> {
            seen.add(child);
            if (!ends.containsKey(child) && isOwn(owner, since, ended, child)) {
                add(child);
                added.add(child);
            }
        });
        return added;
    }

    /**
     * Whether {@code candidate} is not protected, started within {@code [ownerStart, ownerEnd]} (or at or after
     * {@code ownerStart} when {@code ownerEnd} is null), and has no live ancestor below the owner that is protected or older
     * than the owner.
     */
    private boolean isOwn(ProcessHandle owner, Instant ownerStart, @Nullable Instant ownerEnd, ProcessHandle candidate) {
        if (protectedPids.contains(candidate.pid())) {
            return false;
        }
        Optional<Instant> start = candidate.info().startInstant();
        if (start.isEmpty() || start.orElseThrow().isBefore(ownerStart)
                || ownerEnd != null && start.orElseThrow().isAfter(ownerEnd)) {
            return false;
        }
        Set<Long> seen = new HashSet<>();
        seen.add(candidate.pid());
        Optional<ProcessHandle> ancestor = candidate.parent();
        while (ancestor.isPresent()) {
            ProcessHandle current = ancestor.orElseThrow();
            if (current.pid() == owner.pid()) {
                return true;
            }
            if (!seen.add(current.pid()) || protectedPids.contains(current.pid())
                    || current.info().startInstant().filter(before -> before.isBefore(ownerStart)).isPresent()) {
                return false;
            }
            ancestor = current.parent();
        }
        return true;
    }

    /**
     * Ends the tree: asks every process to end and gives them {@code grace} together, then kills as {@link #kill} does. An
     * interrupt ends the grace at once.
     *
     * @param grace zero to kill without asking
     * @return the processes that are still running
     */
    public List<ProcessHandle> end(Duration grace, Duration wait) {
        look();
        if (!grace.isZero()) {
            ask();
            awaitAsked(grace);
            look();
        }
        return kill(wait);
    }

    private void ask() {
        for (ProcessHandle member : handles()) {
            if (!started.containsKey(member)) {
                member.destroy();
            }
        }
        started.values().forEach(Process::destroy);
    }

    /** Waits, at most {@code grace}, until the asked processes have ended; an interrupt ends the wait and stays set. */
    private void awaitAsked(Duration grace) {
        long deadline = System.nanoTime() + grace.toNanos();
        try {
            for (Process process : started.values()) {
                if (!process.waitFor(left(deadline), TimeUnit.NANOSECONDS)) {
                    return;
                }
            }
            // a copy is completed when the grace is over, so the watched ends stay as they are
            CompletableFuture.allOf(ends.values().toArray(CompletableFuture[]::new)).copy()
                    .completeOnTimeout(null, left(deadline), TimeUnit.NANOSECONDS).get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException unwatched) {
            throw new IllegalStateException("the end of a process could not be watched", unwatched);
        }
    }

    /**
     * Kills every process of the tree and waits, at most {@code wait} in each round, until each is seen to end; then reads what
     * each ended one had started and kills that too, until a round finds nothing. A process that was started by this program is
     * waited for until it is gone with its handles. The waits are not interrupted: what was killed is waited for, and an
     * interrupt stays set.
     *
     * @return the processes that are still running: those that did not end in time, or the last found ones of a tree that never
     *         stops starting processes
     */
    public List<ProcessHandle> kill(Duration wait) {
        boolean interrupted = Thread.interrupted();
        List<ProcessHandle> alive = new ArrayList<>();
        List<ProcessHandle> found = handles();
        for (int round = 0; !found.isEmpty(); round++) {
            if (round == ROUNDS) {
                alive.addAll(found);
                break;
            }
            found.forEach(this::destroyForcibly);
            long deadline = System.nanoTime() + wait.toNanos();
            List<ProcessHandle> next = new ArrayList<>();
            for (ProcessHandle member : found) {
                Instant ended = ends.get(member).thenApply(Optional::of)
                        .completeOnTimeout(Optional.empty(), left(deadline), TimeUnit.NANOSECONDS).join().orElse(null);
                if (ended == null && ProcStat.isZombieOrDead(member.pid(), false)) {
                    ended = clock.get();
                }
                Process process = started.get(member);
                if (process != null) {
                    awaitGone(process, deadline);
                    // taken off again for the rest of the rounds, which read files that an interrupt would break off
                    interrupted |= Thread.interrupted();
                }
                if (ended == null) {
                    alive.add(member);
                } else {
                    next.addAll(adopt(member, ended, new HashSet<>()));
                }
            }
            found = next;
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return List.copyOf(alive);
    }

    private void destroyForcibly(ProcessHandle member) {
        Process process = started.get(member);
        if (process == null) {
            member.destroyForcibly();
        } else {
            process.destroyForcibly();
        }
    }

    /**
     * Waits for the process itself, whose wait also covers its handles, where its exit code is there a moment earlier. An
     * interrupt does not end the wait; it is set again when the wait is over.
     */
    private static void awaitGone(Process process, long deadline) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    process.waitFor(left(deadline), TimeUnit.NANOSECONDS);
                    return;
                } catch (InterruptedException again) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static long left(long deadline) {
        return Math.max(0, deadline - System.nanoTime());
    }

    /** Whether {@code handle} is alive and not a zombie or dead process that nobody has collected yet. */
    public static boolean isLive(ProcessHandle handle) {
        return handle.isAlive() && !ProcStat.isZombieOrDead(handle.pid(), false);
    }

    /** The id and the program of each process, for a message about processes that are still running. */
    public static String describe(List<ProcessHandle> processes) {
        return processes.stream()
                .map(process -> "pid " + process.pid() + " " + process.info().command().orElse("(unknown program)"))
                .collect(Collectors.joining(", "));
    }
}
