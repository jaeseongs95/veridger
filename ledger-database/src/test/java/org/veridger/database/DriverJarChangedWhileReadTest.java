// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.driver.DriverLoader;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * DRV-033 (audit2 N4; changed by SFR-031): the jar is opened once, and its file key, size and modification time are read right
 * after the open and again after the read: a jar that changes while it is read is refused as changed while it was read
 * ({@code DRIVER_INVALID}) and never loaded. The jar here is a large file that another thread keeps changing while the loader
 * reads it: the read takes long enough that a change lands inside it; whatever the loader answers, it is never a registration.
 */
@VeridgerKind("UNIT")
class DriverJarChangedWhileReadTest {

    private static final int JAR_BYTES = 24 * 1024 * 1024;
    private static final int ATTEMPTS = 200;
    private static final String CHANGED = "changed while it was read";
    private static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");

    @TempDir
    Path temp;

    /** Runs {@code change} on a thread of its own until the work is over. */
    private static void whileChanging(ChangeOfTheFile change, Path jar, Runnable work) {
        AtomicBoolean stop = new AtomicBoolean();
        Thread changer = new Thread(() -> {
            long step = 0;
            while (!stop.get()) {
                try {
                    change.apply(jar, step++);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }, "jar-changer");
        changer.start();
        try {
            work.run();
        } finally {
            stop.set(true);
            try {
                changer.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @FunctionalInterface
    private interface ChangeOfTheFile {
        void apply(Path jar, long step) throws IOException;
    }

    private Path largeFile(String name) throws IOException {
        Path jar = temp.resolve(name);
        Files.write(jar, new byte[JAR_BYTES]);
        return jar;
    }

    /** Describes the jar until the loader says that it changed; every answer on the way must be a refusal. */
    private static int attemptsUntilRefusedAsChanged(Path jar) {
        DriverLoader loader = new DriverLoader();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            Throwable failure = catchThrowable(() -> loader.describe(jar, "org.postgresql.Driver",
                    "jdbc:postgresql://127.0.0.1:1/changing", NOW));
            // not a driver (it is not even an archive), so no attempt may end in a registration
            assertThat(failure).as("attempt %d must not register the file", attempt).isInstanceOf(InfrastructureException.class);
            InfrastructureException refused = (InfrastructureException) failure;
            assertThat(refused.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
            if (refused.args().getFirst().contains(CHANGED)) {
                return attempt;
            }
        }
        return -1;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6496")
    @Test
    @DisplayName("DRV-033: a jar whose modification time changes while it is read is refused as changed while it was read (DRIVER_INVALID, the path named), not loaded")
    void drv033_aChangedModificationTimeIsRefused() throws IOException {
        Path jar = largeFile("changing-mtime.jar");
        long base = Files.getLastModifiedTime(jar).toMillis();
        int[] attempt = new int[1];

        whileChanging((file, step) -> Files.setLastModifiedTime(file, FileTime.fromMillis(base + 1_000 * (step + 1))), jar,
                () -> attempt[0] = attemptsUntilRefusedAsChanged(jar));

        assertThat(attempt[0]).as("a refusal as changed while it was read within %d attempts", ATTEMPTS).isPositive();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6497")
    @Test
    @DisplayName("DRV-033: a jar whose size changes while it is read is refused as changed while it was read (DRIVER_INVALID), not loaded")
    void drv033_aChangedSizeIsRefused() throws IOException {
        Path jar = largeFile("changing-size.jar");
        int[] attempt = new int[1];

        whileChanging((file, _) -> Files.write(file, new byte[] {1}, StandardOpenOption.APPEND), jar,
                () -> attempt[0] = attemptsUntilRefusedAsChanged(jar));

        assertThat(attempt[0]).as("a refusal as changed while it was read within %d attempts", ATTEMPTS).isPositive();
    }
}
