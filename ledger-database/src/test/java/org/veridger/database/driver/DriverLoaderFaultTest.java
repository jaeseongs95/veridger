// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/**
 * OCV-23 to OCV-24: what the driver loader does when the file system fails it, with the faults put into the host's own
 * file system ({@link FaultFileSystem}) or made with real folders: each failure is DRIVER_INVALID naming what went
 * wrong, the jar is never loaded and no private copy of it is left behind.
 */
@VeridgerKind("UNIT")
class DriverLoaderFaultTest {

    private static final String DRIVER = "org.veridger.database.fake.FakeDriverA";

    @TempDir
    Path temp;

    private Path jar() throws IOException {
        Path jar = temp.resolve("driver.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return jar;
    }

    private static List<String> filesIn(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }

    private static void invalid(ThrowingCallable call, String reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
            assertThat(failure.args()).containsExactly(reason);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6517")
    @Test
    @DisplayName("OCV-23: a jar that cannot be read (not readable, a read that fails, a file that is no regular file once opened) is DRIVER_INVALID naming the jar, and no private copy is left")
    void aJarThatCannotBeReadIsInvalid() throws IOException {
        Path jar = jar();
        Path copies = Files.createDirectory(temp.resolve("copies"));
        DriverLoader loader = DriverLoaders.copyingInto(copies);
        Predicate<Path> theJar = path -> path.equals(jar);

        FaultFileSystem unreadable = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.ACCESS, theJar);
        Path seenUnreadable = unreadable.wrap(jar);
        invalid(() -> loader.describe(seenUnreadable, DRIVER, "jdbc:fake:a", Instant.now()),
                "the jar is not readable: " + jar);

        FaultFileSystem failingRead = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.READ, theJar);
        Path seenFailing = failingRead.wrap(jar);
        invalid(() -> loader.describe(seenFailing, DRIVER, "jdbc:fake:a", Instant.now()), "cannot read " + jar);
        assertThat(failingRead.calls()).containsExactly("READ driver.jar");

        // the checks of the path see a regular file; the attributes read once the jar is open see something else
        FaultFileSystem swapped = new FaultFileSystem(FileSystems.getDefault()).others(FaultFileSystem.nth(3, theJar));
        Path seenSwapped = swapped.wrap(jar);
        invalid(() -> loader.describe(seenSwapped, DRIVER, "jdbc:fake:a", Instant.now()),
                "the jar is not a regular file: " + jar);

        assertThat(filesIn(copies)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6518")
    @Test
    @DisplayName("OCV-24: a private copy that cannot be made (its folder is gone) or cannot be written is DRIVER_INVALID saying so; the jar is unchanged and no copy is left")
    void aPrivateCopyThatCannotBeMadeIsInvalid() throws IOException {
        Path jar = jar();
        byte[] before = Files.readAllBytes(jar);

        Path gone = temp.resolve("gone");
        invalid(() -> DriverLoaders.copyingInto(gone).describe(jar, DRIVER, "jdbc:fake:a", Instant.now()),
                "cannot make a private copy of the jar");
        assertThat(gone).doesNotExist();

        Path copies = Files.createDirectory(temp.resolve("copies"));
        // the first write creates the empty copy, the second writes the bytes of the jar into it
        FaultFileSystem failingWrite = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.WRITE,
                FaultFileSystem.nth(2, path -> path.getParent().equals(copies)));
        invalid(() -> DriverLoaders.copyingInto(failingWrite.wrap(copies)).describe(jar, DRIVER, "jdbc:fake:a",
                Instant.now()), "cannot write the private copy of the jar");
        assertThat(failingWrite.calls()).hasSize(1).allMatch(call -> call.startsWith("WRITE veridger-driver-"));
        assertThat(filesIn(copies)).isEmpty();
        assertThat(Files.readAllBytes(jar)).isEqualTo(before);
    }
}
