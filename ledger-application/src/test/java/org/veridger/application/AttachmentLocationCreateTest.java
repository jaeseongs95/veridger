// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.attachment.AttachmentLocations;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.files.FileKind;
import org.springframework.util.unit.DataSize;

/**
 * I-0101: a place for new uploads that the owner makes by its name alone, below {@code <attachment directory>/locations}. The
 * screen's process only checks and records (it may not write there); the folder is made by the MCP server
 * ({@link AttachmentManagedLocationTest}). A refusal changes nothing: no row, no audit, no folder.
 */
class AttachmentLocationCreateTest {

    private static final OwnerIdentity OWNER = mock(OwnerIdentity.class);

    @TempDir
    Path work;

    private final AttachmentLocationRepository repository = mock(AttachmentLocationRepository.class);
    private final UploadStagingRepository uploads = mock(UploadStagingRepository.class);
    private final OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
    private Path directory;
    private AttachmentLocations service;

    @BeforeEach
    void setUp() throws IOException {
        directory = Files.createDirectory(work.resolve("attachments"));
        service = locations(directory, work.resolve("keys"), List.of());
    }

    private AttachmentLocations locations(Path attachments, Path keys, List<Path> allowed) {
        var properties = new AttachmentProperties(attachments, keys, "key-id", DataSize.ofMegabytes(1),
                DataSize.ofMegabytes(2), DataSize.ofMegabytes(4), 2, DataSize.ofBytes(0), Duration.ofMinutes(10),
                Duration.ofHours(1), Duration.ofMinutes(1), allowed);
        return new AttachmentLocations(properties, repository, uploads, audit);
    }

    private Path place(String name) {
        return directory.resolve("locations").resolve(name);
    }

    @Test
    @DisplayName("I0101-01: a plain new name is recorded as <attachment directory>/locations/<name> and audited; this process makes no folder")
    void i0101_01_createsByName() {
        assertThat(service.create("archive-2026", OWNER)).isEqualTo(Change.SAVED);

        verify(uploads).lockQuotaGate();
        verify(repository).select(anyString(), eq(place("archive-2026").toString()));
        verify(audit).record(eq(OWNER), eq(OwnerAction.ATTACHMENT_LOCATION), eq("attachments"), anyString());
        assertThat(directory.resolve("locations")).as("the screen's process does not write below the attachment directory")
                .doesNotExist();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "..", ".", "a/b", "a\\b", "../x", "..\\x", "/etc", "C:", "c:x", "A", "Archive", ".hidden",
            "trailing.", "x.y", "name with space", "con", "nul", "prn", "aux", "com1", "lpt9", "-leading", "_leading",
            "bad\u0000name", "été", "locations/../x"})
    @DisplayName("I0101-02: a name that is not one plain lower-case step (a separator, .., a dot, a drive letter, a device name, upper case, a space, too long) is refused and nothing is touched")
    void i0101_02_refusesUnsafeNames(String name) {
        assertThat(service.create(name, OWNER)).isEqualTo(Change.INVALID_NAME);

        verifyNoInteractions(repository, uploads, audit);
    }

    @Test
    @DisplayName("I0101-03: a name of 64 characters is refused and one of 63 is accepted")
    void i0101_03_nameLength() {
        assertThat(service.create("a".repeat(64), OWNER)).isEqualTo(Change.INVALID_NAME);
        assertThat(service.create("a".repeat(63), OWNER)).isEqualTo(Change.SAVED);
    }

    @Test
    @DisplayName("I0101-04: a place that is already in use is UNCHANGED and writes nothing")
    void i0101_04_unchanged() {
        when(repository.active()).thenReturn(place("same").toString());

        assertThat(service.create("same", OWNER)).isEqualTo(Change.UNCHANGED);

        verify(repository, never()).select(anyString(), anyString());
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("I0101-05: the attachment directory is missing: UNAVAILABLE and nothing is recorded")
    void i0101_05_attachmentDirectoryMissing() {
        var missing = locations(work.resolve("nowhere"), work.resolve("keys"), List.of());

        assertThat(missing.create("x", OWNER)).isEqualTo(Change.UNAVAILABLE);

        verify(repository, never()).select(anyString(), anyString());
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("I0101-06: a folder of that name that holds other things is NOT_EMPTY; an empty one and one that holds the folders of the files and the quarantine are accepted")
    void i0101_06_existingFolder() throws IOException {
        Path foreign = Files.createDirectories(place("foreign"));
        Files.writeString(foreign.resolve("notes.txt"), "mine");
        Path foreignFolder = Files.createDirectories(place("foreign-folder"));
        Files.createDirectory(foreignFolder.resolve("photos"));
        Files.createDirectories(place("empty"));
        Path product = Files.createDirectories(place("product"));
        Files.createDirectory(product.resolve("ab"));
        Files.createDirectory(product.resolve("orphans"));

        assertThat(service.create("foreign", OWNER)).isEqualTo(Change.NOT_EMPTY);
        assertThat(service.create("foreign-folder", OWNER)).isEqualTo(Change.NOT_EMPTY);
        assertThat(service.create("empty", OWNER)).isEqualTo(Change.SAVED);
        assertThat(service.create("product", OWNER)).isEqualTo(Change.SAVED);
        verify(repository, never()).select(anyString(), eq(foreign.toString()));
        verify(repository, never()).select(anyString(), eq(foreignFolder.toString()));
    }

    @Test
    @DisplayName("I0101-07: a place that is registered is the product's own even with other files in it (it is chosen again)")
    void i0101_07_registeredPlaceIsChosenAgain() throws IOException {
        Path used = Files.createDirectories(place("used"));
        Files.writeString(used.resolve("leftover.txt"), "x");
        when(repository.registered()).thenReturn(List.of(used.toString()));

        assertThat(service.create("used", OWNER)).isEqualTo(Change.SAVED);
    }

    @Test
    @DisplayName("I0101-08: a place that overlaps a registered directory, and an attachment directory inside the key directory, are OVERLAPPING")
    void i0101_08_overlapping() {
        when(repository.registered()).thenReturn(List.of(place("one").resolve("inner").toString()));

        assertThat(service.create("one", OWNER)).isEqualTo(Change.OVERLAPPING);
        verify(repository, never()).select(anyString(), anyString());

        var inKeys = locations(directory, work, List.of());
        assertThat(inKeys.create("two", OWNER)).isEqualTo(Change.OVERLAPPING);
    }

    @Test
    @DisplayName("I0101-09: the list of the screen offers the places it made again and nothing else; a place that is chosen from the list is checked as by its name")
    void i0101_09_createdPathsAndSelectByPath() throws IOException {
        Path other = work.resolve("elsewhere");
        when(repository.registered()).thenReturn(List.of(place("a").toString(), other.toString(), "bad\u0000path",
                place("b").resolve("deeper").toString()));

        assertThat(service.createdPaths()).containsExactly(place("a"));
        assertThat(service.locationsFolder()).isEqualTo(directory.resolve("locations"));

        assertThat(service.select(place("a").toString(), OWNER)).isEqualTo(Change.SAVED);
        assertThat(service.select(place("Upper").toString(), OWNER)).isEqualTo(Change.INVALID_NAME);
        assertThat(service.select(directory.resolve("locations").resolve("..").resolve("x").toString(), OWNER))
                .as("a path that leaves the folder is not a place of the screen and is not in the allowed list")
                .isEqualTo(Change.NOT_ALLOWED);
    }

    @Test
    @DisplayName("I0101-10: a locations folder that is a link or junction out of the attachment directory, and a place that is a link or junction, are UNAVAILABLE and nothing is recorded")
    void i0101_10_linksAreRefused() throws IOException {
        Path outside = Files.createDirectory(work.resolve("outside"));
        Path locationsFolder = directory.resolve("locations");
        Path link = place("link");
        createDirectoryLink(locationsFolder, outside);
        try {
            assertThat(service.create("x", OWNER)).isEqualTo(Change.UNAVAILABLE);

            Files.delete(locationsFolder);
            Files.createDirectory(locationsFolder);
            createDirectoryLink(link, outside);
            assertThat(service.create("link", OWNER)).isEqualTo(Change.UNAVAILABLE);

            Path regular = place("file");
            Files.writeString(regular, "a file where a folder belongs");
            assertThat(service.create("file", OWNER)).isEqualTo(Change.UNAVAILABLE);
            verify(repository, never()).select(anyString(), anyString());
            verifyNoInteractions(audit);
        } finally {
            Files.deleteIfExists(link);
            if (isReparseOrLink(locationsFolder)) {
                Files.deleteIfExists(locationsFolder);
            }
        }
    }

    private static void createDirectoryLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            if (FileKind.of(link.getFileSystem()) != FileKind.ACL) {
                throw unavailable;
            }
            Process process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            try {
                String output;
                try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
                    output = reader.lines().collect(Collectors.joining("\n"));
                }
                int exit = process.waitFor();
                if (exit != 0) {
                    throw new IOException("mklink /J failed (" + exit + "): " + output, unavailable);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                throw new IOException("Interrupted while creating directory junction", interrupted);
            }
        }
    }

    private static boolean isReparseOrLink(Path path) throws IOException {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attrs.isSymbolicLink() || attrs.isOther();
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    @Test
    @DisplayName("I0101-11: a place that is a file where a folder belongs is UNAVAILABLE on every system")
    void i0101_11_fileInsteadOfFolder() throws IOException {
        Files.createDirectory(directory.resolve("locations"));
        Files.writeString(place("file"), "a file where a folder belongs");
        assumeThat(Files.isRegularFile(place("file"))).isTrue();

        assertThat(service.create("file", OWNER)).isEqualTo(Change.UNAVAILABLE);

        verifyNoInteractions(audit);
    }
}
