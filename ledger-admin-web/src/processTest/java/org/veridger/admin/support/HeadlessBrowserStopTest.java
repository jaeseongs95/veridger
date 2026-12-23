// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The stop of the process tree of a run, on processes of the test: each says when it was started, ends when it is stopped (or
 * never), may start a process as it is stopped, and counts how often it was stopped and how often its children were read. The
 * clock of the stop gives the next second each time a process is seen to end, so the outcome does not depend on timing.
 */
@VeridgerKind("CLI")
class HeadlessBrowserStopTest {

    /** The moment the clock of the stop starts from; every process of the test is dated against it. */
    private static final Instant ZERO = Instant.parse("2000-01-01T00:00:00Z");
    private static final Duration GRACE = Duration.ofMillis(200);

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1325")
    @Test
    @DisplayName("PRT-01: a child whose start comes after its parent was seen to end is left alone, also when it shows up "
            + "under a parent that ended in an earlier round; the children of each ended process are read once")
    void prt01_aChildStartedAfterItsParentEndedInAnEarlierRoundIsLeftAlone() throws IOException {
        Clock clock = new Clock();
        FakeProcess parent = new FakeProcess(at(0));
        FakeProcess grandchild = new FakeProcess(at(0));
        FakeProcess child = new FakeProcess(at(0));
        FakeProcess reused = new FakeProcess(ONE_AND_A_HALF);
        // The parent starts a child (with a child of its own) as it is stopped; it ends at second 1. While the child is
        // stopped (it ends at second 2) another process that was given the id of the parent starts a process at 1.5.
        parent.whenStopped = () -> {
            parent.children.add(child);
            child.children.add(grandchild);
        };
        child.whenStopped = () -> parent.children.add(reused);

        HeadlessBrowser.stop(tree(clock, parent), GRACE);

        assertThat(parent.stops).isEqualTo(1);
        assertThat(child.stops).isEqualTo(1);
        assertThat(grandchild.stops).as("the child of the child").isEqualTo(1);
        assertThat(reused.stops).as("started after its parent was seen to end at second 1").isZero();
        assertThat(reused.isAlive()).isTrue();
        assertThat(List.of(parent.reads, child.reads, grandchild.reads)).as("the children of each ended process are read once")
                .containsExactly(1, 1, 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1326")
    @Test
    @DisplayName("PRT-02: each process of a round is read against the moment it was seen to end itself, not the end of the "
            + "last process of the round: a process started between the two is left alone, an older child is stopped")
    void prt02_eachProcessOfARoundHasItsOwnEnd() throws IOException {
        Clock clock = new Clock();
        FakeProcess first = new FakeProcess(at(0));
        FakeProcess second = new FakeProcess(at(0));
        FakeProcess older = new FakeProcess(at(0));
        FakeProcess reused = new FakeProcess(ONE_AND_A_HALF);
        first.children.add(older);
        // The first ends at second 1, the second at second 2; as the second is stopped, a process that was given the id of
        // the first starts a process at 1.5.
        second.whenStopped = () -> first.children.add(reused);

        HeadlessBrowser.stop(tree(clock, first, second), GRACE);

        assertThat(older.stops).as("started before its parent ended").isEqualTo(1);
        assertThat(reused.stops).as("started after its parent was seen to end at second 1").isZero();
        assertThat(List.of(first.reads, second.reads, older.reads)).containsExactly(1, 1, 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1327")
    @Test
    @DisplayName("PRT-03: a process that is still alive when the grace has passed is a failure of the stop that names it, not "
            + "a stopped process; the other processes are still stopped and the children of the live one are not read")
    void prt03_aProcessThatOutlivesTheGraceIsAFailure() {
        Clock clock = new Clock();
        FakeProcess stubborn = new FakeProcess(at(0));
        stubborn.endsWhenStopped = false;
        FakeProcess other = new FakeProcess(at(0));
        FakeProcess child = new FakeProcess(at(0));
        other.children.add(child);
        // the live one is also a child of the other: being read again under it does not make it a new process of the stop
        other.children.add(stubborn);
        HeadlessBrowser.Tree tree = tree(clock, stubborn, other);

        assertThatThrownBy(() -> HeadlessBrowser.stop(tree, GRACE)).isInstanceOf(IOException.class)
                .hasMessageContaining("still alive").hasMessageContaining(stubborn.toString())
                .hasMessageNotContaining(other.toString());
        assertThat(stubborn.stops).isEqualTo(1);
        assertThat(stubborn.reads).as("a process that did not end is not read").isZero();
        assertThat(other.stops).isEqualTo(1);
        assertThat(child.stops).isEqualTo(1);
        assertThat(child.isAlive()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1328")
    @Test
    @DisplayName("PRT-04: a child whose start cannot be read is left alone")
    void prt04_aChildWithoutAStartIsLeftAlone() throws IOException {
        FakeProcess parent = new FakeProcess(at(0));
        FakeProcess unknown = new FakeProcess(null);
        parent.children.add(unknown);

        HeadlessBrowser.stop(tree(new Clock(), parent), GRACE);

        assertThat(parent.stops).isEqualTo(1);
        assertThat(unknown.stops).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1329")
    @Test
    @DisplayName("PRT-05: a tree that starts a new process each time one of it is stopped is a failure after 100 rounds")
    void prt05_aTreeThatNeverStopsStartingIsAFailure() {
        FakeProcess first = new FakeProcess(at(0));
        first.whenStopped = spawning(first);
        HeadlessBrowser.Tree tree = tree(new Clock(), first);

        assertThatThrownBy(() -> HeadlessBrowser.stop(tree, GRACE)).isInstanceOf(IOException.class)
                .hasMessageContaining("after 100 rounds");
        assertThat(first.stops).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1330")
    @Test
    @DisplayName("PRT-06: a process of the tree is added once, and what it holds is seen to end once")
    void prt06_aProcessIsAddedOnce() {
        Clock clock = new Clock();
        FakeProcess process = new FakeProcess(at(0));
        HeadlessBrowser.Tree tree = tree(clock, process, process);

        assertThat(tree.handles()).containsExactly(process);
        process.destroyForcibly();
        assertThat(clock.calls).isEqualTo(1);
        assertThat(tree.contains(process)).isTrue();
        assertThat(tree.contains(new FakeProcess(at(0)))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1317")
    @Test
    @DisplayName("PRT-07: a pre-existing process whose exited parent id was reused on Windows, and its newer descendants, "
            + "are left alone while a real child started within the parent's lifetime is stopped")
    void prt07_preExistingProcessAndItsDescendantsAreLeftAloneOnPidReuse() throws IOException {
        FakeProcess parent = new FakeProcess(at(0));
        FakeProcess realChild = new FakeProcess(at(0));
        realChild.parent = parent;
        FakeProcess preExisting = new FakeProcess(at(-10));
        FakeProcess preExistingChild = new FakeProcess(at(0));
        preExistingChild.parent = preExisting;
        preExisting.children.add(preExistingChild);
        parent.children.add(realChild);
        parent.children.add(preExisting);

        HeadlessBrowser.stop(tree(new Clock(), parent), GRACE, Set.of());

        assertThat(parent.stops).isEqualTo(1);
        assertThat(realChild.stops).as("real child started at/after parent").isEqualTo(1);
        assertThat(preExisting.stops).as("pre-existing process started before parent").isZero();
        assertThat(preExisting.isAlive()).isTrue();
        assertThat(preExistingChild.stops).as("descendant whose live parent predates browser parent").isZero();
        assertThat(preExistingChild.isAlive()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1318")
    @Test
    @DisplayName("PRT-08: the current JVM, its ancestors, and descendants behind a protected process are never stopped")
    void prt08_protectedProcessAndItsDescendantsAreNeverStopped() throws IOException {
        FakeProcess parent = new FakeProcess(at(0));
        FakeProcess protectedAncestor = new FakeProcess(at(0));
        FakeProcess descendantOfProtected = new FakeProcess(at(0));
        descendantOfProtected.parent = protectedAncestor;
        protectedAncestor.children.add(descendantOfProtected);
        FakeProcess realChild = new FakeProcess(at(0));
        parent.children.add(protectedAncestor);
        parent.children.add(realChild);

        HeadlessBrowser.stop(tree(new Clock(), parent), GRACE, Set.of(protectedAncestor.pid()));

        assertThat(parent.stops).isEqualTo(1);
        assertThat(realChild.stops).isEqualTo(1);
        assertThat(protectedAncestor.stops).isZero();
        assertThat(protectedAncestor.isAlive()).isTrue();
        assertThat(descendantOfProtected.stops).isZero();
        assertThat(descendantOfProtected.isAlive()).isTrue();
        assertThat(HeadlessBrowser.currentAndAncestors()).contains(ProcessHandle.current().pid());
    }

    /** A stop hook that starts a child older than the stop, which does the same when it is stopped. */
    private static Runnable spawning(FakeProcess parent) {
        return () -> {
            FakeProcess next = new FakeProcess(at(0));
            next.whenStopped = spawning(next);
            parent.children.add(next);
        };
    }

    private static HeadlessBrowser.Tree tree(Clock clock, FakeProcess... processes) {
        HeadlessBrowser.Tree tree = new HeadlessBrowser.Tree(clock);
        for (FakeProcess process : processes) {
            tree.add(process);
        }
        return tree;
    }

    private static Instant at(long second) {
        return ZERO.plusSeconds(second);
    }

    /** Second 1.5 after {@link #ZERO}: after the end of one process of a round (second 1) and before that of the next (second 2). */
    private static final Instant ONE_AND_A_HALF = ZERO.plusMillis(1500);

    /** Second 1, 2, 3 and so on after {@link #ZERO}, one more each time it is read. */
    private static final class Clock implements Supplier<Instant> {
        private int calls;

        @Override
        public Instant get() {
            calls++;
            return at(calls);
        }
    }

    /** A process of the test; the system lists only processes that are alive, so a process lists only its live children. */
    private static final class FakeProcess implements ProcessHandle {
        private static final AtomicLong IDS = new AtomicLong(100_000);

        private final long pid = IDS.incrementAndGet();
        private final @Nullable Instant start;
        private final List<FakeProcess> children = new ArrayList<>();
        private final CompletableFuture<ProcessHandle> exit = new CompletableFuture<>();
        private @Nullable FakeProcess parent;
        private boolean endsWhenStopped = true;
        private Runnable whenStopped = () -> {};
        private int stops;
        private int reads;

        FakeProcess(@Nullable Instant start) {
            this.start = start;
        }

        @Override
        public long pid() {
            return pid;
        }

        @Override
        public Optional<ProcessHandle> parent() {
            return Optional.ofNullable(parent);
        }

        @Override
        public Stream<ProcessHandle> children() {
            return children.stream().filter(FakeProcess::isAlive).map(ProcessHandle.class::cast);
        }

        @Override
        public Stream<ProcessHandle> descendants() {
            reads++;
            List<ProcessHandle> all = new ArrayList<>();
            collect(this, all);
            return all.stream();
        }

        private static void collect(FakeProcess process, List<ProcessHandle> all) {
            for (FakeProcess child : process.children) {
                if (child.isAlive()) {
                    all.add(child);
                    collect(child, all);
                }
            }
        }

        @Override
        public Info info() {
            return new Info() {
                @Override
                public Optional<String> command() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> commandLine() {
                    return Optional.empty();
                }

                @Override
                public Optional<String[]> arguments() {
                    return Optional.empty();
                }

                @Override
                public Optional<Instant> startInstant() {
                    return Optional.ofNullable(start);
                }

                @Override
                public Optional<Duration> totalCpuDuration() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> user() {
                    return Optional.empty();
                }
            };
        }

        /** A new future each time, as the system gives: completing one of them does not end the process. */
        @Override
        public CompletableFuture<ProcessHandle> onExit() {
            return exit.thenApply(ended -> ended);
        }

        @Override
        public boolean supportsNormalTermination() {
            return true;
        }

        @Override
        public boolean destroy() {
            return destroyForcibly();
        }

        @Override
        public boolean destroyForcibly() {
            stops++;
            whenStopped.run();
            if (endsWhenStopped) {
                exit.complete(this);
            }
            return true;
        }

        @Override
        public boolean isAlive() {
            return !exit.isDone();
        }

        @Override
        public int compareTo(ProcessHandle other) {
            return Long.compare(pid, other.pid());
        }

        @Override
        public String toString() {
            return "process " + pid;
        }
    }
}
