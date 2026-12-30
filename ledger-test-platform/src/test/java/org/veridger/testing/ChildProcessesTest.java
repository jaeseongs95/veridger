// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** What a test is told of a process that could not be ended. */
@VeridgerKind("UNIT")
class ChildProcessesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD05")
    @Test
    @DisplayName("a tree that cannot be ended fails the test with the id and the command of a process that still runs")
    void aProcessThatStillRunsIsNamed() {
        ChildProcesses children = new ChildProcesses();
        children.track(new Endless(Long.MAX_VALUE - 1000));

        assertThatThrownBy(children::close).isInstanceOf(AssertionError.class)
                .hasMessageContaining("pid " + (Long.MAX_VALUE - 1100) + " the-program")
                .hasMessageContaining("command line: the-program --flag");
    }

    /**
     * A process of which each one, once it has ended, turns out to have started another: a tree that never stops starting. No
     * real process of the host is touched, and no time passes.
     */
    private record Endless(long pid) implements ProcessHandle {

        @Override
        public Stream<ProcessHandle> descendants() {
            return Stream.of(new Endless(pid - 1));
        }

        @Override
        public Stream<ProcessHandle> children() {
            return descendants();
        }

        @Override
        public Optional<ProcessHandle> parent() {
            return Optional.empty();
        }

        @Override
        public ProcessHandle.Info info() {
            return new ProcessHandle.Info() {
                @Override
                public Optional<String> command() {
                    return Optional.of("the-program");
                }

                @Override
                public Optional<String> commandLine() {
                    return Optional.of("the-program --flag");
                }

                @Override
                public Optional<String[]> arguments() {
                    return Optional.empty();
                }

                @Override
                public Optional<Instant> startInstant() {
                    return Optional.of(Instant.EPOCH);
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

        @Override
        public CompletableFuture<ProcessHandle> onExit() {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public boolean supportsNormalTermination() {
            return true;
        }

        @Override
        public boolean destroy() {
            return true;
        }

        @Override
        public boolean destroyForcibly() {
            return true;
        }

        @Override
        public boolean isAlive() {
            return false;
        }

        @Override
        public int compareTo(ProcessHandle other) {
            return Long.compare(pid, other.pid());
        }
    }
}
