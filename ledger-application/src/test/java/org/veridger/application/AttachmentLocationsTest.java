// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.attachment.AttachmentLocations;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.DirectoryLinks;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class AttachmentLocationsTest {

    private static final OwnerIdentity OWNER = mock(OwnerIdentity.class);
    /** A choice that is refused by itself is not compared with the place in use. */
    private static final String NOT_COMPARED = "not compared";

    @TempDir
    Path root;

    private final AttachmentLocationRepository repository = mock(AttachmentLocationRepository.class);
    private final UploadStagingRepository uploads = mock(UploadStagingRepository.class);
    private final OwnerAuditWriter audit = mock(OwnerAuditWriter.class);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1240")
    @Test
    void refusesUnsafeOrUnavailableDirectoriesBeforeChangingTheSelection() throws Exception {
        Path directory = root.resolve("attachments");
        Path keyDirectory = root.resolve("keys");
        Path insideStorage = directory.resolve("inside");
        Path insideKeys = keyDirectory.resolve("inside");
        Path missing = root.resolve("missing");
        Path regularFile = Files.createFile(root.resolve("regular-file"));
        var service = locations(directory, keyDirectory, List.of(insideStorage, insideKeys, missing, regularFile));

        for (@Nullable String invalid : new @Nullable String[] {null, "", "x".repeat(1001), "bad\u0000path", "relative",
                root.resolve("not-allowed").toString()}) {
            assertThat(service.select(invalid, NOT_COMPARED, OWNER)).isEqualTo(Change.NOT_ALLOWED);
        }
        assertThat(service.select(insideStorage.toString(), NOT_COMPARED, OWNER)).isEqualTo(Change.OVERLAPPING);
        assertThat(service.select(insideKeys.toString(), NOT_COMPARED, OWNER)).isEqualTo(Change.OVERLAPPING);
        assertThat(service.select(missing.toString(), NOT_COMPARED, OWNER)).isEqualTo(Change.UNAVAILABLE);
        assertThat(service.select(regularFile.toString(), NOT_COMPARED, OWNER)).isEqualTo(Change.UNAVAILABLE);
        verifyNoInteractions(repository, uploads, audit);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1239")
    @Test
    void preservesEarlierLocationsAndSkipsAnUnchangedSelection() throws Exception {
        Path directory = root.resolve("attachments");
        Path alternate = Files.createDirectory(root.resolve("alternate"));
        Path nested = Files.createDirectory(alternate.resolve("nested"));
        var service = locations(directory, root.resolve("keys"), List.of(alternate, nested));
        when(repository.active()).thenReturn(alternate.toString());
        when(repository.registered()).thenReturn(List.of(alternate.toString()));

        assertThat(service.select(alternate.toString(), service.shown(), OWNER)).isEqualTo(Change.UNCHANGED);
        assertThat(service.select(nested.toString(), service.shown(), OWNER)).isEqualTo(Change.OVERLAPPING);
        verifyNoInteractions(audit);

        var primaryStore = mock(AttachmentStore.class);
        var alternateStore = mock(AttachmentStore.class);
        when(primaryStore.at(alternate.toString())).thenReturn(alternateStore);
        assertThat(service.stores(primaryStore)).containsExactly(primaryStore, alternateStore);
        assertThat(service.select(directory.toString(), service.shown(), OWNER)).isEqualTo(Change.SAVED);
        verify(audit).record(eq(OWNER),
                eq(OwnerAction.ATTACHMENT_LOCATION),
                eq("attachments"), anyString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8026")
    @Test
    @DisplayName("a place that the links of the settings lead to is no place of new uploads: not the folder of the keys, nor the folder of the files")
    void refusesThePlacesThatLinksLeadTo() throws Exception {
        Path place = Files.createDirectory(root.resolve("place"));
        Path link = root.resolve("link");
        DirectoryLinks.createDirectoryLink(link, place);
        try {
            Path other = Files.createDirectory(root.resolve("other"));

            assertThat(locations(root.resolve("attachments"), link, List.of(place, other)).select(place.toString(), NOT_COMPARED, OWNER))
                    .as("the folder of the keys").isEqualTo(Change.OVERLAPPING);
            var storageIsLinked = locations(link, root.resolve("keys"), List.of(place, other));
            assertThat(storageIsLinked.select(place.toString(), NOT_COMPARED, OWNER)).as("the folder of the files")
                    .isEqualTo(Change.OVERLAPPING);
            assertThat(locations(root.resolve("attachments"), link.resolve("to-be-made"), List.of(place, other))
                    .select(place.toString(), NOT_COMPARED, OWNER)).as("a folder of the keys that is not there yet")
                    .isEqualTo(Change.OVERLAPPING);
            verifyNoInteractions(repository, uploads, audit);
            assertThat(storageIsLinked.select(other.toString(), storageIsLinked.shown(), OWNER)).isEqualTo(Change.SAVED);
        } finally {
            Files.deleteIfExists(link);
        }
    }

    private AttachmentLocations locations(Path directory, Path keys, List<Path> allowed) {
        var properties = new AttachmentProperties(directory, keys, "key-id", DataSize.ofMegabytes(1),
                DataSize.ofMegabytes(2), DataSize.ofMegabytes(4), 2, DataSize.ofBytes(0), Duration.ofMinutes(10),
                Duration.ofHours(1), Duration.ofMinutes(1), allowed);
        return new AttachmentLocations(properties, repository, uploads, audit);
    }
}
