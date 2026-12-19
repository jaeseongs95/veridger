// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileLocksTest {

    @TempDir
    Path dir;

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
            assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(second.isDone()).as("the second thread is still waiting while the first holds the lock").isFalse();
            held.close();
            assertThat(second.get(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    @DisplayName("a wait that outlives its limit is Busy; a closed hold can be closed again, lets go of the lock and frees the turn")
    void aWaitPastItsLimitIsBusy() throws Exception {
        Path file = Files.createFile(dir.resolve("b.lck"));
        FileLocks.Held held = FileLocks.lock(file, Duration.ofSeconds(5));
        long started = System.nanoTime();
        assertThatThrownBy(() -> FileLocks.lock(file, Duration.ofMillis(200))).isInstanceOf(FileLocks.Busy.class)
                .hasMessageContaining("200 ms");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(150));
        held.close();
        held.close();
        assertThat(held.lock().isValid()).as("the lock went with its channel").isFalse();
        try (FileLocks.Held mine = FileLocks.lock(file, Duration.ofMillis(200))) {
            assertThat(mine.lock().isValid()).as("the turn was given back").isTrue();
        }
    }

    @Test
    @DisplayName("the lock file is the caller's to make: a missing one is not created, and the turn of a failed lock is given back")
    void aMissingLockFileIsNotMade() throws Exception {
        Path file = dir.resolve("missing.lck");
        assertThatThrownBy(() -> FileLocks.lock(file, Duration.ofSeconds(5))).isInstanceOf(NoSuchFileException.class);
        assertThat(file).doesNotExist();
        Files.createFile(file);
        try (FileLocks.Held mine = FileLocks.lock(file, Duration.ofMillis(200))) {
            assertThat(mine.lock().isValid()).isTrue();
        }
    }
}
