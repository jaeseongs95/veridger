// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.application.support.AttachmentSettings;
import org.veridger.application.support.StoreFixture;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/** A key file or a folder that cannot be looked at is never told as missing: a key is not "gone" and a place is not "free". */
@VeridgerKind("UNIT")
class UnreadableKeysAndLocationsTest {

    private static final OwnerIdentity OWNER = mock(OwnerIdentity.class);

    private StoreFixture fixture;
    private FaultFileSystem faults;

    @BeforeEach
    void open() {
        fixture = StoreFixture.create();
        faults = new FaultFileSystem(FileSystems.getDefault());
    }

    @AfterEach
    void close() {
        fixture.close();
    }

    private static void assertFails(ThrowingCallable call, InfrastructureCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7615")
    @Test
    @DisplayName("a key file or a key folder that cannot be looked at is a failure of the storage; only a missing file is a missing key")
    void anUnreadableKeyIsNotMissing() {
        Path keyFolder = fixture.properties().keyDirectory();
        AttachmentKeys.UploadPlaces noUploads = List::of;
        AttachmentKeys keys = TestBeans.assemble(AttachmentKeys.class, List.of(AttachmentSettings.properties(
                fixture.properties().directory(), faults.wrap(keyFolder), fixture.keyId()), fixture.files(), new SecureRandom(),
                noUploads));
        Path keyFile = keyFolder.resolve(fixture.keyId());

        faults.failing(Operation.READ_ATTRIBUTES, keyFile::equals);
        assertFails(keys::active, InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR);
        assertFails(() -> keys.requirePresent(List.of(), List.of()), InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR);

        faults.failing(Operation.READ_ATTRIBUTES, keyFolder::equals);
        assertFails(() -> keys.requirePresent(List.of(), List.of()), InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR);

        faults.failing(Operation.READ_ATTRIBUTES, _ -> false);
        assertThat(keys.active().id()).isEqualTo(fixture.keyId());
        assertFails(() -> keys.byId("key-that-is-not-there"), InfrastructureCode.ARTIFACT_KEY_MISSING);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7616")
    @Test
    @DisplayName("a place whose folder, or the folder above it, cannot be looked at is unavailable and is not recorded")
    void anUnreadablePlaceIsNotFree() throws IOException {
        Path directory = fixture.properties().directory();
        Path root = directory.resolve(AttachmentProperties.LOCATIONS_FOLDER);
        Path place = Files.createDirectories(root.resolve("archive"));
        Files.writeString(place.resolve("notes.txt"), "of somebody else");
        AttachmentLocationRepository repository = mock(AttachmentLocationRepository.class);
        UploadStagingRepository uploads = mock(UploadStagingRepository.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        AttachmentLocations locations = TestBeans.assemble(AttachmentLocations.class, List.of(
                AttachmentSettings.properties(faults.wrap(directory),
                fixture.properties().keyDirectory(), fixture.keyId()), repository, uploads, audit));

        for (Path unreadable : List.of(root, place)) {
            faults.failing(Operation.READ_ATTRIBUTES, unreadable::equals);
            assertThat(locations.create("archive", "not compared", OWNER)).as("%s", unreadable).isEqualTo(Change.UNAVAILABLE);
        }
        verifyNoInteractions(repository, uploads, audit);

        faults.failing(Operation.READ_ATTRIBUTES, _ -> false);
        assertThat(locations.create("archive", "not compared", OWNER)).isEqualTo(Change.NOT_EMPTY);
    }
}
