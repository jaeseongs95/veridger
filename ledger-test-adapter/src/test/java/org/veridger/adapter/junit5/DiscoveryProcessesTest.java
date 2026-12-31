// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@VeridgerKind("UNIT")
class DiscoveryProcessesTest {

    private static final Instant STARTED = Instant.parse("2026-01-01T00:00:10Z");
    private static final Instant SEEN_ENDED = STARTED.plusSeconds(10);
    private static final Instant BETWEEN = STARTED.plusSeconds(5);

    private final Listed discovery = new Listed(100, STARTED, null);
    private final DiscoveryProcesses own = new DiscoveryProcesses(100, STARTED, Set.of(1L, 2L));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWRD02")
    @Test
    @DisplayName("a process below the discovery that started while its parent lived is one of the discovery")
    void aDescendantOfTheDiscoveryIsItsOwn() {
        Listed child = new Listed(101, BETWEEN, discovery);

        assertThat(own.holds(child, SEEN_ENDED)).isTrue();
        assertThat(own.holds(new Listed(102, BETWEEN, child), SEEN_ENDED)).isTrue();
        // its parent has ended, so the system names none
        assertThat(own.holds(new Listed(103, BETWEEN, null), SEEN_ENDED)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWRD03")
    @Test
    @DisplayName("a listed process that is not surely one of the discovery is left alone")
    void aProcessOfSomebodyElseIsLeftAlone() {
        assertThat(own.holds(new Listed(101, null, discovery), SEEN_ENDED)).as("start unknown").isFalse();
        assertThat(own.holds(new Listed(101, STARTED.minusSeconds(1), null), SEEN_ENDED)).as("older").isFalse();
        assertThat(own.holds(new Listed(101, SEEN_ENDED.plusSeconds(1), null), SEEN_ENDED)).as("later than the parent").isFalse();
        assertThat(own.holds(new Listed(1, BETWEEN, discovery), SEEN_ENDED)).as("this process").isFalse();
        assertThat(own.holds(new Listed(101, BETWEEN, new Listed(2, BETWEEN, discovery)), SEEN_ENDED))
                .as("below an ancestor of this process").isFalse();
        assertThat(own.holds(new Listed(101, BETWEEN, new Listed(50, STARTED.minusSeconds(1), null)), SEEN_ENDED))
                .as("below an older process").isFalse();
        assertThat(new DiscoveryProcesses(100, null, Set.of()).holds(new Listed(101, BETWEEN, discovery), SEEN_ENDED))
                .as("start of the discovery unknown").isFalse();
    }

    /** A process as the system lists it: its id, when it started and the parent that the system names. */
    private record Listed(long pid, @Nullable Instant start, @Nullable Listed listedParent) implements ProcessHandle {

        @Override
        public Optional<ProcessHandle> parent() {
            return Optional.ofNullable(listedParent);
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
                public Optional<java.time.Duration> totalCpuDuration() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> user() {
                    return Optional.empty();
                }
            };
        }

        @Override
        public Stream<ProcessHandle> children() {
            return Stream.empty();
        }

        @Override
        public Stream<ProcessHandle> descendants() {
            return Stream.empty();
        }

        @Override
        public CompletableFuture<ProcessHandle> onExit() {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public boolean supportsNormalTermination() {
            return false;
        }

        @Override
        public boolean destroy() {
            return false;
        }

        @Override
        public boolean destroyForcibly() {
            return false;
        }

        @Override
        public boolean isAlive() {
            return true;
        }

        @Override
        public int compareTo(ProcessHandle other) {
            return Long.compare(pid, other.pid());
        }
    }
}
