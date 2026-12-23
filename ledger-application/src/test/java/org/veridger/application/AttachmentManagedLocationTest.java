// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.support.StoreFixture;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;

/**
 * the MCP server makes a place that the owner's screen chose by its name ({@code <attachment directory>/locations/<name>})
 * when the next upload begins, owner-only, and a place anywhere else is still the operator's to make. Before the first upload the
 * place is empty for the check (nothing to prepare, nothing to list), so the screen's process, which may not write there, can run
 * the check.
 */
@VeridgerKind("UNIT")
class AttachmentManagedLocationTest {

    private StoreFixture fixture;
    private Path place;

    @BeforeEach
    void open() {
        fixture = StoreFixture.create();
        place = fixture.properties().locationsDirectory().resolve("archive");
    }

    @AfterEach
    void close() {
        fixture.close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1131")
    @Test
    @DisplayName("a chosen place that is not made yet is empty for the check: prepare makes nothing, the lists are empty")
    void pendingPlaceIsEmptyForTheCheck() {
        AttachmentStore pending = fixture.store().at(place.toString());

        pending.prepare();

        assertThat(pending.list()).isEmpty();
        assertThat(pending.listQuarantined()).isEmpty();
        assertThat(place).doesNotExist();
        assertThat(fixture.properties().locationsDirectory()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1134")
    @Test
    @DisplayName("the begin of the next upload (the disk check) makes the folder of the place, the quarantine folder and the locations folder; the first chunk is written in it")
    void theUploadMakesThePlace() {
        AttachmentStore target = fixture.store().at(place.toString());

        target.requireDiskSpace(1);

        assertThat(place).isDirectory();
        assertThat(place.resolve("orphans")).isDirectory();
        byte[] chunk = {1, 2, 3, 4};
        StorageKey key = fixture.storageKeys().next();
        long stored = target.append(key, fixture.keyId(), 0, 0, chunk, Sha256.ofBytes(chunk));
        assertThat(stored).isPositive();
        assertThat(place.resolve(key.folder()).resolve(key.hex())).isRegularFile();
        assertThat(target.exists(key)).isTrue();
        assertThat(fixture.store().exists(key)).as("not in the installation directory").isFalse();
        assertThat(target.list()).singleElement().satisfies(file -> assertThat(file.key()).isEqualTo(key));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1132")
    @Test
    @DisplayName("(POSIX; runs when the volume supports POSIX permissions): the locations folder and the place are made owner-only (0700), the folder of a file below them too")
    void ownerOnlyOnPosix() throws IOException {
        Assumptions.assumeTrue(Files.getFileStore(fixture.root()).supportsFileAttributeView("posix"),
                "requires a file store supporting POSIX file permissions");
        AttachmentStore target = fixture.store().at(place.toString());

        target.requireDiskSpace(1);
        byte[] chunk = {9, 9};
        StorageKey key = fixture.storageKeys().next();
        target.append(key, fixture.keyId(), 0, 0, chunk, Sha256.ofBytes(chunk));

        for (Path folder : new Path[] {fixture.properties().locationsDirectory(), place, place.resolve("orphans"),
            place.resolve(key.folder())}) {
            assertThat(mode(folder)).as(folder.getFileName().toString()).isEqualTo("rwx------");
        }
        assertThat(mode(place.resolve(key.folder()).resolve(key.hex()))).isEqualTo("rw-------");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1135")
    @Test
    @DisplayName("a directory that is not a place of the screen (another volume, or a folder that is not directly below locations) is still the operator's to make: a missing one is refused, nothing is made")
    void otherDirectoriesStayTheOperatorsToMake() {
        Path alternate = fixture.root().resolve("alternate");
        Path nested = fixture.properties().locationsDirectory().resolve("one").resolve("two");

        for (Path other : new Path[] {alternate, nested}) {
            AttachmentStore target = fixture.store().at(other.toString());
            assertThatThrownBy(() -> target.requireDiskSpace(1)).isInstanceOfSatisfying(InfrastructureException.class,
                    failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
            assertThat(other).doesNotExist();
        }
        assertThat(fixture.properties().locationsDirectory()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1133")
    @Test
    @DisplayName("the installation directory is not a managed place: a prepared one keeps working as before and the folder of an operator that exists is used as it is")
    void existingOperatorDirectoryIsUsed() throws IOException {
        Path alternate = Files.createDirectory(fixture.root().resolve("alternate"));
        AttachmentStore target = fixture.store().at(alternate.toString());

        target.requireDiskSpace(1);
        target.prepare();

        assertThat(alternate.resolve("orphans")).isDirectory();
        assertThat(fixture.properties().locationsDirectory()).doesNotExist();
    }

    private static String mode(Path path) {
        try {
            return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }
}
