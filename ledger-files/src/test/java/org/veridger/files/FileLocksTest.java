// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.Waits;
import org.veridger.testing.files.FaultFileSystem;

@VeridgerKind("UNIT")
class FileLocksTest {

    @TempDir
    Path dir;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7198")
    @Test
    @DisplayName("a second thread of the process waits its turn instead of failing at once, and gets the lock when the first lets go")
    void aSecondThreadWaitsForTheFirst() throws Exception {
        Path file = Files.createFile(dir.resolve("a.lck"));
        CountDownLatch waiting = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            FileLocks.Held held = FileLocks.lock(file, Duration.ofSeconds(5));
            Future<Boolean> second = pool.submit(() -> {
                waiting.countDown();
                try (FileLocks.Held mine = FileLocks.lock(file, Duration.ofSeconds(30))) {
                    return mine.lock().isValid();
                }
            });
            assertThat(waiting.await(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).isTrue();
            assertThat(second.isDone()).as("the second thread is still waiting while the first holds the lock").isFalse();
            held.close();
            assertThat(second.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7199")
    @Test
    @DisplayName("a wait that outlives its limit is Busy; a closed hold can be closed again, lets go of the lock and frees the turn")
    void aWaitPastItsLimitIsBusy() throws Exception {
        Path file = Files.createFile(dir.resolve("b.lck"));
        FileLocks.Held held = FileLocks.lock(file, Duration.ofSeconds(5));
        long started = System.nanoTime();
        assertThatThrownBy(() -> {
            try (FileLocks.Held unexpected = FileLocks.lock(file, Duration.ofMillis(200))) {
                throw new AssertionError("expected lock to fail: " + unexpected.lock());
            }
        }).isInstanceOf(FileLocks.Busy.class).hasMessageContaining("200 ms");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(150));
        held.close();
        held.close();
        assertThat(held.lock().isValid()).as("the lock went with its channel").isFalse();
        try (FileLocks.Held mine = FileLocks.lock(file, Duration.ofMillis(200))) {
            assertThat(mine.lock().isValid()).as("the turn was given back").isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7200")
    @Test
    @DisplayName("the lock file is the caller's to make: a missing one is not created, and the turn of a failed lock is given back")
    void aMissingLockFileIsNotMade() throws Exception {
        Path file = dir.resolve("missing.lck");
        assertThatThrownBy(() -> {
            try (FileLocks.Held unexpected = FileLocks.lock(file, Duration.ofSeconds(5))) {
                throw new AssertionError("expected lock to fail: " + unexpected.lock());
            }
        }).isInstanceOf(NoSuchFileException.class);
        assertThat(file).doesNotExist();
        Files.createFile(file);
        try (FileLocks.Held mine = FileLocks.lock(file, Duration.ofMillis(200))) {
            assertThat(mine.lock().isValid()).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7201")
    @Test
    @DisplayName("the turn of a file is kept only while a thread holds or waits for it: a closed, failed or timed out lock leaves none")
    void aTurnIsNotKeptAfterItsLastUser() throws Exception {
        Path file = Files.createFile(dir.resolve("turn.lck"));
        try (FileLocks.Held held = FileLocks.lock(file, Duration.ofSeconds(5))) {
            assertThat(held.lock().isValid() && FileLocks.hasTurn(file)).isTrue();
            assertThatThrownBy(() -> {
                try (FileLocks.Held unexpected = FileLocks.lock(file, Duration.ZERO)) {
                    throw new AssertionError("expected lock to fail: " + unexpected.lock());
                }
            }).isInstanceOf(FileLocks.Busy.class);
            assertThat(FileLocks.hasTurn(file)).as("the holder still has it after the waiter gave up").isTrue();
        }
        assertThat(FileLocks.hasTurn(file)).as("the last user took the turn out of the table").isFalse();
        try (FileLocks.Held again = FileLocks.lock(file, Duration.ofSeconds(5))) {
            assertThat(again.lock().isValid()).isTrue();
        }
        assertThat(FileLocks.hasTurn(file)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7202")
    @Test
    @DisplayName("a limit longer than the clock can count waits as long as it can, and a spent (negative) limit does not wait")
    void aLimitBeyondTheClockIsTheLongestWait() throws Exception {
        Path file = Files.createFile(dir.resolve("long.lck"));
        for (Duration longest : new Duration[] {Duration.ofMillis(Long.MAX_VALUE), Duration.ofSeconds(Long.MAX_VALUE)}) {
            try (FileLocks.Held held = FileLocks.lock(file, longest)) {
                assertThat(held.lock().isValid()).isTrue();
                assertThatThrownBy(() -> {
                    try (FileLocks.Held unexpected = FileLocks.lock(file, Duration.ofMillis(-1))) {
                        throw new AssertionError("expected lock to fail: " + unexpected.lock());
                    }
                }).isInstanceOf(FileLocks.Busy.class);
            }
        }
        assertThat(FileLocks.hasTurn(file)).isFalse();
        assertThat(new FileLocks.Busy(file, Duration.ofSeconds(Long.MAX_VALUE))).as("a Busy of the longest limit can still be told")
                .hasMessageContaining(Long.MAX_VALUE + " ms");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7203")
    @Test
    @DisplayName("when the operating system refuses the lock at once, the channel that asked for it is closed and the turn is given back")
    void aRefusedLockClosesItsChannel() throws Exception {
        FaultFileSystem files = new FaultFileSystem(FileSystems.getDefault());
        Path real = Files.createFile(dir.resolve("refused.lck"));
        Path file = files.wrap(real);
        try (FileChannel other = FileChannel.open(real, StandardOpenOption.WRITE); FileLock outside = other.lock()) {
            assertThat(outside.isValid()).isTrue();
            assertThatThrownBy(() -> {
                try (FileLocks.Held unexpected = FileLocks.lock(file, Duration.ofSeconds(5))) {
                    throw new AssertionError("expected lock to fail: " + unexpected.lock());
                }
            }).isInstanceOf(OverlappingFileLockException.class);
        }
        assertThat(files.asynchronousChannels()).hasSize(1).noneMatch(AsynchronousFileChannel::isOpen);
        assertThat(FileLocks.hasTurn(file)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7204")
    @Test
    @DisplayName("an Error while the channel is opened or the lock is waited for is thrown as it is, closes the channel, gives the turn "
            + "back and keeps a failure to close as suppressed")
    void anErrorGivesTheTurnBack() throws Exception {
        Path real = Files.createFile(dir.resolve("error.lck"));
        LinkageError broken = new LinkageError("broken");
        FaultFileSystem opening = new FaultFileSystem(FileSystems.getDefault()).failing(FaultFileSystem.Operation.WRITE, _ -> {
            throw broken;
        });
        assertThatThrownBy(lockAndFail(opening.wrap(real))).isSameAs(broken);
        assertThat(FileLocks.hasTurn(opening.wrap(real))).isFalse();

        FaultFileSystem waiting = new FaultFileSystem(FileSystems.getDefault()).failingLocks(broken);
        assertThatThrownBy(lockAndFail(waiting.wrap(real))).isSameAs(broken)
                .satisfies(failure -> assertThat(failure.getSuppressed()).extracting(Throwable::getMessage)
                        .containsExactly("simulated CLOSE failure"));
        assertThat(waiting.asynchronousChannels()).hasSize(1).noneMatch(AsynchronousFileChannel::isOpen);
        assertThat(FileLocks.hasTurn(waiting.wrap(real))).isFalse();
    }

    private static ThrowingCallable lockAndFail(Path file) {
        return () -> {
            try (FileLocks.Held unexpected = FileLocks.lock(file, Duration.ofSeconds(5))) {
                throw new AssertionError("expected lock to fail: " + unexpected.lock());
            }
        };
    }
}
