// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.driver.DriverLoader;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Meanwhile;
import org.veridger.testing.files.FaultFileSystem.Operation;

/**
 * DRV-033 (audit2 N4; changed by SFR-031): the jar is opened once, and its file key, size and modification time are read right
 * after the open and again after the read: a jar that changes while it is read is refused as changed while it was read
 * ({@code DRIVER_INVALID}) and never loaded. The change is made on the real file after the last byte was read and before the jar is
 * looked at again, so it lands inside the read every time.
 */
@VeridgerKind("UNIT")
class DriverJarChangedWhileReadTest {

    private static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");

    @TempDir
    Path temp;

    /** Describes a jar that {@code change} changes while it is read; the answer has to be a refusal. */
    private static InfrastructureException refusedWhenChanged(Path jar, Meanwhile change) {
        AtomicBoolean opened = new AtomicBoolean();
        // the first look at the open jar is before its first byte is read, the second one after its last
        Predicate<Path> lookAfterTheRead = FaultFileSystem.nth(2, path -> opened.get() && path.equals(jar));
        FaultFileSystem files = new FaultFileSystem(FileSystems.getDefault())
                .failing(Operation.READ, path -> {
                    opened.compareAndSet(false, path.equals(jar));
                    return false;
                })
                .failing(Operation.READ_ATTRIBUTES, path -> {
                    if (lookAfterTheRead.test(path)) {
                        applyTo(path, change);
                    }
                    return false;
                });
        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class,
                () -> new DriverLoader().describe(files.wrap(jar), "org.postgresql.Driver",
                        "jdbc:postgresql://127.0.0.1:1/changing", NOW));
        assertThat(refused).as("the changed file is not registered").isNotNull();
        return refused;
    }

    private static void applyTo(Path jar, Meanwhile change) {
        try {
            change.on(jar);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void assertRefusedAsChanged(InfrastructureException refused, Path jar) {
        assertThat(refused.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(refused.args()).containsExactly("the jar changed while it was read: " + jar);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6496")
    @Test
    @DisplayName("DRV-033: a jar whose modification time changes while it is read is refused as changed while it was read (DRIVER_INVALID, the path named), not loaded")
    void drv033_aChangedModificationTimeIsRefused() throws IOException {
        Path jar = Files.write(temp.resolve("changing-mtime.jar"), new byte[1024]);
        FileTime later = FileTime.fromMillis(Files.getLastModifiedTime(jar).toMillis() + 1_000);

        assertRefusedAsChanged(refusedWhenChanged(jar, file -> Files.setLastModifiedTime(file, later)), jar);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6497")
    @Test
    @DisplayName("DRV-033: a jar whose size changes while it is read is refused as changed while it was read (DRIVER_INVALID), not loaded")
    void drv033_aChangedSizeIsRefused() throws IOException {
        Path jar = Files.write(temp.resolve("changing-size.jar"), new byte[1024]);
        FileTime before = Files.getLastModifiedTime(jar);

        // the modification time is put back: only the size tells that the file changed
        assertRefusedAsChanged(refusedWhenChanged(jar, file -> {
            Files.write(file, new byte[] {1}, StandardOpenOption.APPEND);
            Files.setLastModifiedTime(file, before);
        }), jar);
    }
}
