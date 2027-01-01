// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.refusal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.application.attachment.AttachmentPanels.Download;
import org.veridger.application.attachment.AttachmentPanels.FilePanel;
import org.veridger.application.attachment.AttachmentPanels.Panel;
import org.veridger.application.attachment.AttachmentPanels.State;
import org.veridger.application.attachment.AttachmentMaintenanceService.KeyState;
import org.veridger.application.attachment.AttachmentMaintenanceService.KeyUse;
import org.veridger.application.attachment.AttachmentStore.StoredFile;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.BegunFile;
import org.veridger.application.attachment.UploadCommands.Chunk;
import org.veridger.application.attachment.UploadCommands.Page;
import org.veridger.application.attachment.UploadService.BeginPlan;
import org.veridger.application.attachment.UploadService.ChunkPlan;
import org.veridger.application.attachment.UploadService.FileView;
import org.veridger.application.support.ServiceAccounts;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.testing.TestOwners;

/**
 * Branch and boundary tests for {@link AttachmentFlow}, {@link AttachmentPanels}, {@link AttachmentRekey},
 * {@link AttachmentKeys}, {@link AttachmentLocations}, and {@link UploadCommands}.
 */
@VeridgerKind("UNIT")
class AttachmentSupportBranchTest {

    private static final Instant NOW = Instant.parse("2026-11-05T12:00:00Z");
    private static final AuthorId AUTHOR = AuthorId.of("claude:attach");
    private static final Sha256 HELLO_SHA = Sha256.ofBytes("hello".getBytes(StandardCharsets.UTF_8));
    private static final StorageKeys STORAGE_KEYS = TestBeans.assemble(StorageKeys.class, List.of(new SecureRandom()));

    /** The keys of these settings and these files, with no upload that would hold one of them. */
    private static AttachmentKeys keysOf(AttachmentProperties properties, PrivateFiles files) {
        AttachmentKeys.UploadPlaces noUploads = List::of;
        return TestBeans.assemble(AttachmentKeys.class, List.of(properties, files, new SecureRandom(), noUploads));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0511")
    @Test
    @DisplayName("AttachmentFlow handles duplicate begin race, chunk cleanup on record error, and download length mismatch")
    void attachmentFlowEdgeBranches() throws IOException {
        UploadService uploadService = mock(UploadService.class);
        AttachmentStore store = mock(AttachmentStore.class);
        AttachmentLocationRepository locations = mock(AttachmentLocationRepository.class);
        AttachmentFlow flow = new AttachmentFlow(uploadService, store, locations);

        when(locations.active()).thenReturn(null);
        when(store.at(null)).thenReturn(store);

        // DuplicateKeyException on begin falls back to resolveDuplicateBegin
        BeginFile file = new BeginFile("a.txt", "text/plain", 5L, HELLO_SHA.hex());
        Begin beginCmd = new Begin("op-dup", List.of(file), "evidence");
        Begun resolved = new Begun(UUID.randomUUID().toString(),
                List.of(new BegunFile(0, UUID.randomUUID().toString(), 5L, HELLO_SHA.hex())),
                AttachmentProperties.CHUNK_BYTES, NOW, AUTHOR.value());
        when(uploadService.planBegin(AUTHOR.value(), beginCmd)).thenReturn(new BeginPlan.Create(5L));
        when(uploadService.begin(AUTHOR.value(), beginCmd, null)).thenThrow(new DuplicateKeyException("race"));
        when(uploadService.resolveDuplicateBegin(AUTHOR.value(), beginCmd)).thenReturn(resolved);
        assertThat(flow.begin(AUTHOR.value(), beginCmd)).isEqualTo(resolved);

        // Oversized base64 string and null/empty/oversized plain chunk bytes are rejected
        String oversizedBase64 = "A".repeat((AttachmentProperties.CHUNK_BYTES + 2) / 3 * 4 + 1);
        assertThatThrownBy(() -> flow.chunk(AUTHOR.value(), new Chunk("u1", 0L, oversizedBase64, HELLO_SHA.hex())))
                .satisfies(refusal("data", ValidationReason.MUST_BE_AT_MOST_CHARS, "349528"));
        assertThatThrownBy(() -> flow.chunkBytes(AUTHOR.value(), "u1", 0L, null, HELLO_SHA.hex()))
                .satisfies(refusal("data", ValidationReason.OUT_OF_RANGE, "1", String.valueOf(AttachmentProperties.CHUNK_BYTES)));
        assertThatThrownBy(() -> flow.chunkBytes(AUTHOR.value(), "u1", 0L, new byte[0], HELLO_SHA.hex()))
                .satisfies(refusal("data", ValidationReason.OUT_OF_RANGE, "1", String.valueOf(AttachmentProperties.CHUNK_BYTES)));
        assertThatThrownBy(() -> flow.chunkBytes(AUTHOR.value(), "u1", 0L,
                new byte[AttachmentProperties.CHUNK_BYTES + 1], HELLO_SHA.hex()))
                .satisfies(refusal("data", ValidationReason.OUT_OF_RANGE, "1", String.valueOf(AttachmentProperties.CHUNK_BYTES)));

        // Failed recordChunk removes new file only on sequence 0 and preserves existing file on sequence > 0
        byte[] hello = "hello".getBytes(StandardCharsets.UTF_8);
        StorageKey key0 = STORAGE_KEYS.next();
        UploadStaging row0 = new UploadStaging("u0", "a0", 0, AUTHOR, "op", "a.txt", "text/plain",
                10L, HELLO_SHA, 0L, 0L, 0L, null, key0, "k1", UploadState.STAGING, NOW, NOW, NOW, null);
        when(uploadService.planChunk(AUTHOR.value(), "u0", 0L, 5, HELLO_SHA)).thenReturn(new ChunkPlan.Append(row0));
        when(store.append(key0, "k1", 0L, 0L, hello, HELLO_SHA)).thenReturn(37L);
        when(uploadService.recordChunk(AUTHOR.value(), row0, 37L, 5, HELLO_SHA))
                .thenThrow(new ConflictException(ConflictCode.ARTIFACT_EXPIRED, List.of("u0")));
        assertThatThrownBy(() -> flow.chunkBytes(AUTHOR.value(), "u0", 0L, hello, HELLO_SHA.hex()))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_EXPIRED));
        verify(store).remove(key0);

        StorageKey key1 = STORAGE_KEYS.next();
        UploadStaging row1 = new UploadStaging("u1", "a1", 0, AUTHOR, "op", "a.txt", "text/plain",
                10L, HELLO_SHA, 5L, 37L, 1L, HELLO_SHA, key1, "k1", UploadState.STAGING, NOW, NOW, NOW, null);
        when(uploadService.planChunk(AUTHOR.value(), "u1", 1L, 5, HELLO_SHA)).thenReturn(new ChunkPlan.Append(row1));
        when(store.append(key1, "k1", 37L, 1L, hello, HELLO_SHA)).thenReturn(74L);
        when(uploadService.recordChunk(AUTHOR.value(), row1, 74L, 5, HELLO_SHA))
                .thenThrow(new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of("race")));
        assertThatThrownBy(() -> flow.chunkBytes(AUTHOR.value(), "u1", 1L, hello, HELLO_SHA.hex()))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_CHUNK_CONFLICT));
        verify(store, never()).remove(key1);

        // authorizeDownload and copyDownload (exact length succeeds, mismatch throws IOException)
        String attId = UUID.randomUUID().toString();
        FileView view = new FileView(
                new Attachment(attId, AUTHOR, NOW),
                new AttachmentFile(attId, 0, "a.txt", "text/plain", 5L, HELLO_SHA),
                new AttachmentStorage(attId, 0, 0, key0, "k1", NOW, null));
        when(uploadService.downloadView(AUTHOR, attId, 0)).thenReturn(view);
        assertThat(flow.authorizeDownload(AUTHOR, attId, 0)).isEqualTo(view);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        when(store.stream(key0, "k1", out)).thenReturn(5L);
        flow.copyDownload(view, out);

        when(store.stream(key0, "k1", out)).thenReturn(3L);
        assertThatThrownBy(() -> flow.copyDownload(view, out))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("length");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0507")
    @Test
    @DisplayName("AttachmentPanels covers unconfigured mode, text decoding, split utf8 truncation, download, and copy errors")
    void attachmentPanelsBranches() throws IOException {
        AttachmentReadService read = mock(AttachmentReadService.class);
        AtomicReference<@Nullable AttachmentStore> storeRef = new AtomicReference<>();
        AttachmentPanels unconfigured = new AttachmentPanels(read, providerOf(storeRef));

        String attId = UUID.randomUUID().toString();
        Attachment attachment = new Attachment(attId, AUTHOR, NOW);
        AttachmentFile jsonFile = new AttachmentFile(attId, 0, "data.json", "application/json; charset=utf-8", 0L, HELLO_SHA);
        AttachmentFile binFile = new AttachmentFile(attId, 1, "raw.bin", "application/octet-stream", 10L, HELLO_SHA);
        AttachmentStorage storage0 = new AttachmentStorage(attId, 0, 0, STORAGE_KEYS.next(), "k1", NOW, null);

        // Unconfigured checks
        assertThat(unconfigured.configured()).isFalse();
        assertThat(unconfigured.downloadableFiles(attId)).isEmpty();
        assertThat(unconfigured.downloadableFilesByAttachment(List.of(attId))).isEmpty();
        when(read.find(attId)).thenReturn(Optional.empty());
        assertThat(unconfigured.panel(attId, true).state()).isEqualTo(State.NOT_FOUND);

        when(read.find(attId)).thenReturn(Optional.of(attachment));
        when(read.filesOf(attId)).thenReturn(List.of());
        assertThat(unconfigured.panel(attId, true).state()).isEqualTo(State.NOT_CONFIGURED);

        when(read.filesOf(attId)).thenReturn(List.of(jsonFile));
        Panel unconfiguredWithFile = unconfigured.panel(attId, true);
        assertThat(unconfiguredWithFile.state()).isEqualTo(State.NOT_CONFIGURED);
        assertThat(unconfiguredWithFile.files()).singleElement().satisfies(fp -> {
            assertThat(fp.isText()).isFalse();
            assertThat(fp.isDownload()).isFalse();
        });
        assertThatThrownBy(() -> unconfigured.download(attId, 0))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        // Configured store
        AttachmentStore store = mock(AttachmentStore.class);
        when(store.at(null)).thenReturn(store);
        AtomicReference<@Nullable AttachmentStore> configuredRef = new AtomicReference<>(store);
        AttachmentPanels panels = new AttachmentPanels(read, providerOf(configuredRef));

        assertThat(panels.configured()).isTrue();
        when(read.filesOf(attId)).thenReturn(List.of(jsonFile));
        assertThat(panels.downloadableFiles(attId)).containsExactly(jsonFile);
        assertThat(panels.downloadableFilesByAttachment(null)).isEmpty();
        assertThat(panels.downloadableFilesByAttachment(List.of())).isEmpty();
        when(read.filesOfAll(List.of(attId))).thenReturn(Map.of(attId, List.of(jsonFile)));
        assertThat(panels.downloadableFilesByAttachment(List.of(attId))).containsEntry(attId, List.of(jsonFile));

        // Empty bundle with configured store -> UNAVAILABLE
        when(read.filesOf(attId)).thenReturn(List.of());
        assertThat(panels.panel(attId, true).state()).isEqualTo(State.UNAVAILABLE);

        // Preview false -> DOWNLOAD without reading store
        when(read.filesOf(attId)).thenReturn(List.of(jsonFile));
        when(read.currentStoragesOf(attId)).thenReturn(Map.of(0, storage0));
        Panel noPreview = panels.panel(attId, false);
        assertThat(noPreview.state()).isEqualTo(State.DOWNLOAD);
        assertThat(noPreview.files().getFirst().isDownload()).isTrue();
        assertThat(noPreview.files().getFirst().isText()).isFalse();

        // Preview true on 0-byte application/json -> TEXT with empty string
        Panel emptyJson = panels.panel(attId, true);
        assertThat(emptyJson.state()).isEqualTo(State.TEXT);
        assertThat(emptyJson.files().getFirst().isText()).isTrue();
        assertThat(emptyJson.files().getFirst().isDownload()).isTrue();

        // Missing storage row -> UNAVAILABLE
        when(read.currentStoragesOf(attId)).thenReturn(Map.of());
        assertThat(panels.panel(attId, true).state()).isEqualTo(State.UNAVAILABLE);

        // Non-text media type -> DOWNLOAD
        when(read.filesOf(attId)).thenReturn(List.of(binFile));
        when(read.currentStoragesOf(attId)).thenReturn(Map.of(1, storage0));
        assertThat(panels.panel(attId, true).state()).isEqualTo(State.DOWNLOAD);

        // Invalid UTF-8 on uncut text file -> DOWNLOAD
        AttachmentFile badUtf8File = new AttachmentFile(attId, 0, "bad.txt", "text/plain", 2L, HELLO_SHA);
        when(read.filesOf(attId)).thenReturn(List.of(badUtf8File));
        when(read.currentStoragesOf(attId)).thenReturn(Map.of(0, storage0));
        when(store.read(storage0.storageKey(), "k1", 0, 2))
                .thenReturn(new AttachmentStore.Page(new byte[] {(byte) 0xFF, (byte) 0xFE}, 0L, 2L));
        assertThat(panels.panel(attId, true).state()).isEqualTo(State.DOWNLOAD);

        // Truncated text file ending with partial multibyte UTF-8 sequence drops split bytes and returns TEXT
        AttachmentFile bigText = new AttachmentFile(attId, 0, "big.txt", "text/plain",
                AttachmentPanels.TEXT_BYTES + 10L, HELLO_SHA);
        byte[] splitUtf8 = new byte[] {'h', 'i', (byte) 0xEA, (byte) 0xB0};
        when(read.filesOf(attId)).thenReturn(List.of(bigText));
        when(store.read(storage0.storageKey(), "k1", 0, AttachmentPanels.TEXT_BYTES))
                .thenReturn(new AttachmentStore.Page(splitUtf8, 0L, bigText.sizeBytes()));
        FilePanel splitPanel = panels.panel(attId, true).files().getFirst();
        assertThat(splitPanel.state()).isEqualTo(State.TEXT);
        assertThat(splitPanel.text()).isEqualTo("hi");
        assertThat(splitPanel.truncated()).isTrue();

        // Multi-file bundle panel loads all current storages in one batch call without per-file currentStorage queries
        clearInvocations(read);
        AttachmentStorage storage1 = new AttachmentStorage(attId, 1, 0, STORAGE_KEYS.next(), "k1", NOW, null);
        when(read.filesOf(attId)).thenReturn(List.of(jsonFile, binFile));
        when(read.currentStoragesOf(attId)).thenReturn(Map.of(0, storage0, 1, storage1));
        Panel multiFilePanel = panels.panel(attId, true);
        assertThat(multiFilePanel.files()).hasSize(2);
        verify(read, times(1)).currentStoragesOf(attId);
        verify(read, never()).currentStorage(anyString(), anyInt());

        // Store read failure -> UNAVAILABLE
        when(read.filesOf(attId)).thenReturn(List.of(bigText));
        when(read.currentStoragesOf(attId)).thenReturn(Map.of(0, storage0));
        when(store.read(storage0.storageKey(), "k1", 0, AttachmentPanels.TEXT_BYTES))
                .thenThrow(new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of()));
        assertThat(panels.panel(attId, true).state()).isEqualTo(State.UNAVAILABLE);

        // download validation branches and copy branches
        assertThatThrownBy(() -> panels.download(attId, -1))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));
        assertThatThrownBy(() -> panels.download("not-a-uuid", 0))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));
        when(read.fileAt(attId, 0)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> panels.download(attId, 0))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        when(read.fileAt(attId, 0)).thenReturn(Optional.of(binFile));
        when(read.currentStorage(attId, 0)).thenReturn(Optional.of(storage0));
        Download dl = panels.download(attId, 0);
        assertThat(dl.fileName()).isEqualTo("raw.bin");
        assertThat(dl.sizeBytes()).isEqualTo(10L);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        when(store.stream(storage0.storageKey(), "k1", out)).thenReturn(10L);
        panels.copy(dl, out);

        when(store.stream(storage0.storageKey(), "k1", out)).thenReturn(4L);
        assertThatThrownBy(() -> panels.copy(dl, out))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ended early");

        configuredRef.set(null);
        assertThatThrownBy(() -> panels.copy(dl, out))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0512")
    @Test
    @DisplayName("AttachmentRekey validates active and source key ids and skips lost concurrent races")
    void attachmentRekeyBranches(@TempDir Path temp) {
        AttachmentMaintenanceService maintenance = mock(AttachmentMaintenanceService.class);
        AttachmentStore store = mock(AttachmentStore.class);
        OwnerIdentity owner = TestOwners.OWNER;

        AttachmentProperties noActive = props(temp, null);
        AttachmentRekey unconfigured = TestBeans.assemble(AttachmentRekey.class, List.of(maintenance, store, new SecureRandom(),
                noActive));
        assertThatThrownBy(() -> unconfigured.rekey(owner, "key-old"))
                .isInstanceOf(IllegalStateException.class).hasMessage("ledger.attachments.active-key-id is not set");

        AttachmentProperties blankActive = props(temp, "   ");
        assertThatThrownBy(() -> TestBeans.assemble(AttachmentRekey.class, List.of(maintenance, store, new SecureRandom(),
                blankActive)).rekey(owner, "key-old"))
                .isInstanceOf(IllegalStateException.class).hasMessage("ledger.attachments.active-key-id is not set");

        AttachmentProperties active = props(temp, "key-new");
        AttachmentRekey rekey = TestBeans.assemble(AttachmentRekey.class, List.of(maintenance, store, new SecureRandom(), active
                ));

        assertThatThrownBy(() -> rekey.rekey(owner, null))
                .satisfies(refusal("from", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> rekey.rekey(owner, "  "))
                .satisfies(refusal("from", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> rekey.rekey(owner, "key-new"))
                .satisfies(refusal("from", ValidationReason.MUST_DIFFER_FROM, "ledger.attachments.active-key-id"));

        // 3 copies: first rewritten, second returns false (already replaced), third throws DuplicateKeyException
        StorageKey k1 = STORAGE_KEYS.next();
        StorageKey k2 = STORAGE_KEYS.next();
        StorageKey k3 = STORAGE_KEYS.next();
        AttachmentStorage s1 = new AttachmentStorage("att-1", 0, 0, k1, "key-old", NOW, null);
        AttachmentStorage s2 = new AttachmentStorage("att-2", 0, 0, k2, "key-old", NOW, null);
        AttachmentStorage s3 = new AttachmentStorage("att-3", 0, 0, k3, "key-old", NOW, null);
        when(maintenance.currentCopiesOfKey("key-old")).thenReturn(List.of(s1, s2, s3));
        when(store.at(null)).thenReturn(store);
        when(maintenance.addRekeyedFile(eq("att-1"), eq(0), eq(k1), any(), eq("key-new"), eq(owner))).thenReturn(true);
        when(maintenance.addRekeyedFile(eq("att-2"), eq(0), eq(k2), any(), eq("key-new"), eq(owner))).thenReturn(false);
        when(maintenance.addRekeyedFile(eq("att-3"), eq(0), eq(k3), any(), eq("key-new"), eq(owner)))
                .thenThrow(new DuplicateKeyException("lost race"));

        AttachmentRekey.Result result = rekey.rekey(owner, "key-old");
        assertThat(result).isEqualTo(new AttachmentRekey.Result(1, 2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0509")
    @Test
    @DisplayName("AttachmentKeys handles active lookup, bad sizes, short reads, io errors, and missing key folders")
    void attachmentKeysBranches(@TempDir Path temp) throws IOException {
        Path keyDir = temp.resolve("keys");
        AttachmentProperties missingDirProps = new AttachmentProperties(temp.resolve("att"), keyDir, "key-a",
                DataSize.ofMegabytes(1), DataSize.ofMegabytes(2), DataSize.ofMegabytes(4), DataSize.ofBytes(0),
                Duration.ofMinutes(10), Duration.ofHours(1), Duration.ofMinutes(1), List.of());
        PrivateFiles realFiles = TestBeans.assemble(PrivateFiles.class, List.of(ServiceAccounts.DEFAULT));
        AttachmentKeys keys = keysOf(missingDirProps, realFiles);

        // requirePresent when key directory does not exist -> ARTIFACT_KEY_MISSING
        assertThatThrownBy(() -> keys.requirePresent(List.of(), List.of()))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_KEY_MISSING));

        // Null keyId -> ARTIFACT_KEY_MISSING
        assertThatThrownBy(() -> keys.byId(null))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_KEY_MISSING));

        // Create key, verify active() and requirePresent(list)
        String createdId = keys.create();
        AttachmentProperties activeProps = new AttachmentProperties(temp.resolve("att"), keyDir, createdId,
                DataSize.ofMegabytes(1), DataSize.ofMegabytes(2), DataSize.ofMegabytes(4), DataSize.ofBytes(0),
                Duration.ofMinutes(10), Duration.ofHours(1), Duration.ofMinutes(1), List.of());
        AttachmentKeys activeKeys = keysOf(activeProps, realFiles);
        AttachmentKeys.Key loaded = activeKeys.active();
        assertThat(loaded.id()).isEqualTo(createdId);
        assertThat(loaded.toString()).isEqualTo("Key[" + createdId + ", hidden]");
        activeKeys.requirePresent(List.of(createdId), List.of());

        // Wrong-length key file (16 bytes) -> ARTIFACT_KEY_MISSING
        Files.write(keyDir.resolve("key-short"), new byte[16]);
        assertThatThrownBy(() -> activeKeys.byId("key-short"))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_KEY_MISSING));

        // Premature EOF (-1) and IOException during byId / create via mocked PrivateFiles
        PrivateFiles mockFiles = mock(PrivateFiles.class);
        AttachmentKeys mockedKeys = keysOf(activeProps, mockFiles);
        FileChannel eofChannel = mock(FileChannel.class);
        when(eofChannel.size()).thenReturn(32L);
        when(eofChannel.read(any(ByteBuffer.class))).thenReturn(-1);
        when(mockFiles.openKeyFile(keyDir.resolve(createdId))).thenReturn(eofChannel);
        assertThatThrownBy(() -> mockedKeys.byId(createdId))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_KEY_MISSING));

        when(mockFiles.openKeyFile(keyDir.resolve(createdId))).thenThrow(new IOException("key read io"));
        assertThatThrownBy(() -> mockedKeys.byId(createdId))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));

        doThrow(new IOException("key create io")).when(mockFiles).writeNewKeyFile(any(), any());
        assertThatThrownBy(mockedKeys::create)
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0508")
    @Test
    @DisplayName("AttachmentLocations covers activePath fallback, file-as-directory guards, and unchanged default selection")
    void attachmentLocationsBranches(@TempDir Path temp) throws IOException {
        AttachmentLocationRepository repo = mock(AttachmentLocationRepository.class);
        UploadStagingRepository uploads = mock(UploadStagingRepository.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);

        Path dir = Files.createDirectory(temp.resolve("attachments"));
        Path keysDir = temp.resolve("keys");
        AttachmentProperties properties = new AttachmentProperties(dir, keysDir, "k1", DataSize.ofMegabytes(1),
                DataSize.ofMegabytes(2), DataSize.ofMegabytes(4), DataSize.ofBytes(0), Duration.ofMinutes(10),
                Duration.ofHours(1), Duration.ofMinutes(1), List.of());
        AttachmentLocations locations = TestBeans.assemble(AttachmentLocations.class, List.of(properties, repo, uploads, audit));

        // activePath falls back to properties.directory() when active is null, and returns active when set
        when(repo.active()).thenReturn(null);
        assertThat(locations.activePath()).isEqualTo(dir.toString());
        assertThat(locations.select(dir.toString(), locations.shown(), TestOwners.OWNER)).isEqualTo(Change.UNCHANGED);

        Path alt = Files.createDirectory(temp.resolve("alt"));
        when(repo.active()).thenReturn(alt.toString());
        assertThat(locations.activePath()).isEqualTo(alt.toString());

        // locations folder exists as a regular file -> UNAVAILABLE
        Path locationsFile = dir.resolve(AttachmentProperties.LOCATIONS_FOLDER);
        Files.writeString(locationsFile, "not a directory");
        assertThat(locations.create("valid-name", locations.shown(), TestOwners.OWNER)).isEqualTo(Change.UNAVAILABLE);

        // attachment directory itself is a regular file -> UNAVAILABLE
        Path fileAsDir = Files.writeString(temp.resolve("file-as-dir"), "not a directory");
        AttachmentProperties fileProps = new AttachmentProperties(fileAsDir, keysDir, "k1", DataSize.ofMegabytes(1),
                DataSize.ofMegabytes(2), DataSize.ofMegabytes(4), DataSize.ofBytes(0), Duration.ofMinutes(10),
                Duration.ofHours(1), Duration.ofMinutes(1), List.of());
        AttachmentLocations fileLocations = TestBeans.assemble(AttachmentLocations.class, List.of(fileProps, repo, uploads,
                audit));
        assertThat(fileLocations.create("valid-name", fileLocations.shown(), TestOwners.OWNER)).isEqualTo(Change.UNAVAILABLE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0506")
    @Test
    @DisplayName("UploadCommands Page equals and hashCode compare every field, the bytes by content, and its text names the "
            + "number of bytes, never the bytes")
    void uploadCommandsPageValueSemantics() {
        byte[] bytes = "abc".getBytes(StandardCharsets.UTF_8);
        Page base = new Page("att-1", 0, 0L, 3L, 3, bytes, "text/plain", "a.txt");
        Page same = new Page("att-1", 0, 0L, 3L, 3, new byte[] {'a', 'b', 'c'}, "text/plain", "a.txt");

        assertThat(List.of(base, same)).as("itself and a page of the same values").allMatch(base::equals);
        assertThat(base)
                .hasSameHashCodeAs(same)
                .isNotEqualTo("other-type")
                .isNotEqualTo(new Page("att-2", 0, 0L, 3L, 3, bytes, "text/plain", "a.txt"))
                .isNotEqualTo(new Page("att-1", 1, 0L, 3L, 3, bytes, "text/plain", "a.txt"))
                .isNotEqualTo(new Page("att-1", 0, 1L, 3L, 3, bytes, "text/plain", "a.txt"))
                .isNotEqualTo(new Page("att-1", 0, 0L, 4L, 3, bytes, "text/plain", "a.txt"))
                .isNotEqualTo(new Page("att-1", 0, 0L, 3L, 2, bytes, "text/plain", "a.txt"))
                .isNotEqualTo(new Page("att-1", 0, 0L, 3L, 3, new byte[] {'x', 'b', 'c'}, "text/plain", "a.txt"))
                .isNotEqualTo(new Page("att-1", 0, 0L, 3L, 3, bytes, "application/json", "a.txt"))
                .isNotEqualTo(new Page("att-1", 0, 0L, 3L, 3, bytes, "text/plain", "b.txt"));
        assertThat(base.toString())
                .contains("attachmentId=att-1")
                .contains("mediaType=text/plain")
                .contains("fileName=a.txt")
                .contains("data=3 bytes")
                .doesNotContain("97, 98, 99");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0510")
    @Test
    @DisplayName("AttachmentMaintenanceService.keyUses and AttachmentCheck.run batch disk key resolution")
    void attachmentMaintenanceAndCheckBatchKeyUses(@TempDir Path temp) {
        var uploads = mock(org.veridger.database.repository.UploadStagingRepository.class);
        var attachments = mock(org.veridger.database.repository.AttachmentRepository.class);
        var files = mock(org.veridger.database.repository.AttachmentFileRepository.class);
        var storages = mock(org.veridger.database.repository.AttachmentStorageRepository.class);
        var audit = mock(org.veridger.database.repository.OwnerAuditRepository.class);
        var ids = mock(org.veridger.database.repository.IdAllocator.class);
        var clock = java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC);

        AttachmentMaintenanceService maintenance = TestBeans.assemble(AttachmentMaintenanceService.class, List.of(uploads,
                attachments, files, storages, audit, ids, clock));

        assertThat(maintenance.keyUses(null)).isEmpty();
        assertThat(maintenance.keyUses(List.of())).isEmpty();

        StorageKey kCurrent = STORAGE_KEYS.next();
        StorageKey kReplaced = STORAGE_KEYS.next();
        StorageKey kStaged = STORAGE_KEYS.next();
        StorageKey kOrphan = STORAGE_KEYS.next();
        Instant replacedAt = NOW.minusSeconds(120);

        when(storages.keyStatuses(List.of(kCurrent, kReplaced, kStaged, kOrphan))).thenReturn(Map.of(
                kCurrent, new org.veridger.database.repository.AttachmentStorageRepository.StoredKeyStatus(true, null),
                kReplaced, new org.veridger.database.repository.AttachmentStorageRepository.StoredKeyStatus(false,
                        replacedAt)));
        when(uploads.heldStorageKeys(List.of(kStaged, kOrphan))).thenReturn(Set.of(kStaged));

        Map<StorageKey, KeyUse> uses = maintenance.keyUses(
                List.of(kCurrent, kCurrent, kReplaced, kStaged, kOrphan));
        assertThat(uses).containsEntry(kCurrent, new KeyUse(KeyState.IN_USE, null))
                .containsEntry(kReplaced, new KeyUse(KeyState.REPLACED, replacedAt))
                .containsEntry(kStaged, new KeyUse(KeyState.IN_USE, null))
                .containsEntry(kOrphan, new KeyUse(KeyState.UNREFERENCED, null));

        // When every key is present in attachment_storage, upload_staging is not queried at all
        when(storages.keyStatuses(List.of(kCurrent))).thenReturn(Map.of(
                kCurrent, new org.veridger.database.repository.AttachmentStorageRepository.StoredKeyStatus(true, null)));
        assertThat(maintenance.keyUses(List.of(kCurrent))).containsEntry(kCurrent, new KeyUse(KeyState.IN_USE, null));
        verify(uploads, never()).heldStorageKeys(List.of(kCurrent));

        // AttachmentCheck.run batches quarantined and active files via maintenance.keyUses
        AttachmentMaintenanceService mockMaint = mock(AttachmentMaintenanceService.class);
        AttachmentStore store = mock(AttachmentStore.class);
        AttachmentLocations locations = mock(AttachmentLocations.class);
        AttachmentProperties props = props(temp, "k1");
        AttachmentCheck check = TestBeans.assemble(AttachmentCheck.class,
                List.of(mockMaint, store, props, clock, locations));

        StorageKey kQuarRestore = STORAGE_KEYS.next();
        StorageKey kQuarKeep = STORAGE_KEYS.next();
        StorageKey kActReplacedOld = STORAGE_KEYS.next();
        StorageKey kActReplacedYoung = STORAGE_KEYS.next();
        StorageKey kActOrphanOld = STORAGE_KEYS.next();
        StorageKey kActOrphanYoung = STORAGE_KEYS.next();
        StorageKey kActInUse = STORAGE_KEYS.next();
        Instant oldTime = NOW.minus(Duration.ofHours(2));
        Instant youngTime = NOW.minus(Duration.ofMinutes(1));

        when(locations.stores(store)).thenReturn(List.of(store));
        when(store.listQuarantined()).thenReturn(List.of(
                new StoredFile(kQuarRestore, oldTime),
                new StoredFile(kQuarKeep, oldTime)));
        when(store.list()).thenReturn(List.of(
                new StoredFile(kActReplacedOld, oldTime),
                new StoredFile(kActReplacedYoung, youngTime),
                new StoredFile(kActOrphanOld, oldTime),
                new StoredFile(kActOrphanYoung, youngTime),
                new StoredFile(kActInUse, oldTime)));
        when(mockMaint.keyUses(List.of(kQuarRestore, kQuarKeep))).thenReturn(Map.of(
                kQuarRestore, new KeyUse(KeyState.IN_USE, null)));
        when(mockMaint.keyUses(List.of(kActReplacedOld, kActReplacedYoung, kActOrphanOld, kActOrphanYoung, kActInUse)))
                .thenReturn(Map.of(
                        kActReplacedOld, new KeyUse(KeyState.REPLACED, oldTime),
                        kActReplacedYoung, new KeyUse(KeyState.REPLACED, youngTime),
                        kActOrphanOld, new KeyUse(KeyState.UNREFERENCED, null),
                        kActOrphanYoung, new KeyUse(KeyState.UNREFERENCED, null),
                        kActInUse, new KeyUse(KeyState.IN_USE, null)));
        when(mockMaint.storedEntriesAfter("", 1000))
                .thenReturn(new AttachmentMaintenanceService.StoredPage(List.of(), 0, ""));
        when(mockMaint.unreferencedAttachmentIds()).thenReturn(List.of());
        when(mockMaint.reconcileQuota(true)).thenReturn(new AttachmentMaintenanceService.QuotaDrift(0L, 0L));

        AttachmentCheck.Report report = check.run(true);
        assertThat(report.restored()).isEqualTo(1);
        assertThat(report.replacedQuarantined()).isEqualTo(1);
        assertThat(report.orphansQuarantined()).isEqualTo(1);
        assertThat(report.orphansWaiting()).isEqualTo(1);
        verify(store).restore(kQuarRestore);
        verify(store).quarantine(kActReplacedOld);
        verify(store).quarantine(kActOrphanOld);
        verify(mockMaint, never()).keyUse(any());
    }

    private static ObjectProvider<AttachmentStore> providerOf(AtomicReference<@Nullable AttachmentStore> holder) {
        return new ObjectProvider<>() {
            @Override
            public AttachmentStore getObject(@Nullable Object... args) {
                return Objects.requireNonNull(holder.get());
            }

            @Override
            public @Nullable AttachmentStore getIfAvailable() {
                return holder.get();
            }

            @Override
            public @Nullable AttachmentStore getIfUnique() {
                return holder.get();
            }

            @Override
            public AttachmentStore getObject() {
                return Objects.requireNonNull(holder.get());
            }

            @Override
            public Stream<AttachmentStore> stream() {
                AttachmentStore value = holder.get();
                return value == null ? Stream.empty() : Stream.of(value);
            }
        };
    }

    private static AttachmentProperties props(Path temp, @Nullable String activeKeyId) {
        return new AttachmentProperties(temp.resolve("att"), temp.resolve("keys"), activeKeyId,
                DataSize.ofMegabytes(1), DataSize.ofMegabytes(2), DataSize.ofMegabytes(4), DataSize.ofBytes(0),
                Duration.ofMinutes(10), Duration.ofHours(1), Duration.ofMinutes(1), List.of());
    }
}
