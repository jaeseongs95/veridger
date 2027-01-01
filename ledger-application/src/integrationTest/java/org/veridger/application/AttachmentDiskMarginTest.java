// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.application.attachment.UploadService;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.AttachmentSettings;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.StoreFixture;
import org.veridger.application.support.TestTrees;
import org.veridger.application.support.Uploads;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.TestBeans;
import org.veridger.domain.error.ValidationReason;

/**
 * ATA-039 (design edition 8): {@code disk-margin-bytes}. The margin is set larger than any disk, so that "usable - size < margin" holds
 * without a disk that is really full: a new upload and a chunk are refused with ARTIFACT_STORAGE_FULL, its details name the three numbers,
 * the caller learns nothing of the disk before the gate has passed, and nothing is written.
 */
@VeridgerKind("INT")
@AttachmentContext
class AttachmentDiskMarginTest {

    /** The settings of the fixture with a margin that no disk can keep. */
    private static AttachmentProperties fullDisk(StoreFixture fixture) {
        AttachmentProperties current = fixture.properties();
        return new AttachmentProperties(current.directory(), current.keyDirectory(), Objects.requireNonNull(current.activeKeyId()),
                current.maxFileBytes(), current.stagingBudgetBytes(), current.attachmentBudgetBytes(),
                DataSize.ofGigabytes(1_000_000), current.uploadTtl(), current.orphanGrace(), current.reaperInterval(), List.of());
    }

    private static AttachmentStore fullStore(StoreFixture fixture) {
        return AttachmentStore.create(fullDisk(fixture), fixture.files(), fixture.keys(), fixture.cipher());
    }

    /** The upload flow of the context over a store whose disk is full. */
    private static AttachmentFlow fullFlow(Scenario s, StoreFixture fixture) {
        return TestBeans.assemble(AttachmentFlow.class,
                List.of(s.bean(UploadService.class), fullStore(fixture), s.bean(AttachmentLocationRepository.class)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8018")
    @Test
    @DisplayName("ATA-039: a begin with a margin that the disk cannot keep is refused with ARTIFACT_STORAGE_FULL (the three numbers in the details), no row; a caller without an attestation gets the gate's answer, not the disk's")
    void ata039_beginOnAFullDisk(Scenario s) {
        String actor = s.actorWith("issue");
        StoreFixture fixture = StoreFixture.create();
        try {
            AttachmentFlow flow = fullFlow(s, fixture);

            LedgerException full = Expect.failure(() -> flow.begin(actor, Uploads.begin(Uploads.body(600, 51))),
                    ConflictCode.ARTIFACT_STORAGE_FULL);

            assertThat(full.details()).containsKeys("requestedBytes", "usableBytes", "marginBytes");
            // 600 plaintext bytes + 32-byte file header + 32-byte chunk overhead = 664 encrypted bytes upper bound
            assertThat(full.details().get("requestedBytes")).containsExactly("664");
            assertThat(Long.parseLong(full.details().get("marginBytes").getFirst())).isEqualTo(DataSize.ofGigabytes(1_000_000).toBytes());
            assertThat(s.uploadStagingCountForOwner(actor)).as("no row").isZero();
            Expect.fails(() -> flow.begin(null, Uploads.begin(Uploads.body(600, 52))), TrustCode.HOST_ATTESTATION_REQUIRED);
        } finally {
            fixture.close();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8019")
    @Test
    @DisplayName("on a full disk, an idempotent begin replay succeeds without touching disk, and invalid or over-limit requests fail VALIDATION_FAILED/ARTIFACT_LIMIT without creating the attachment directory")
    void lowDiskIdempotentReplayAndInvalidOrOverLimitBegin(Scenario s) {
        String actor = s.actorWith("issue");
        StoreFixture fixture = StoreFixture.create();
        try {
            AttachmentFlow flow = fullFlow(s, fixture);
            AttachmentProperties properties = fixture.properties();
            Path dir = properties.directory();
            TestTrees.delete(dir);
            assertThat(dir).doesNotExist();

            // 1) Invalid begin fails VALIDATION_FAILED without touching disk or creating directory
            Expect.refused(() -> flow.begin(actor, new Begin(" ", List.of(), null)), "operationKey", ValidationReason.REQUIRED);
            assertThat(dir).as("invalid begin must not create attachment directory").doesNotExist();

            // 2) Over-limit (100 GB > max-file-bytes) fails ARTIFACT_LIMIT without touching disk or creating directory
            Begin huge = new Begin("margin-huge-" + Scenario.uuid(),
                    List.of(new BeginFile("huge.bin", "application/octet-stream", 100_000_000_000L, "a".repeat(64))), null);
            Expect.fails(() -> flow.begin(actor, huge), ConflictCode.ARTIFACT_LIMIT);
            assertThat(dir).as("over-limit begin must not create attachment directory").doesNotExist();

            // 3) Existing begun bundle replays idempotently on a full disk instead of failing ARTIFACT_STORAGE_FULL
            String opKey = "margin-replay-" + Scenario.uuid();
            byte[] body = Uploads.body(512, 55);
            Begin replayCmd = Uploads.begin(opKey, body);
            BeginFile declared = Objects.requireNonNull(Objects.requireNonNull(replayCmd.files()).getFirst());
            String attachmentId = UUID.randomUUID().toString();
            String uploadId = UUID.randomUUID().toString();
            // the row stays in the database of the context, whose start check asks for the key file of every open upload
            String keyId = Objects.requireNonNull(s.bean(AttachmentProperties.class).activeKeyId());
            Instant now = s.bean(Clock.class).instant().truncatedTo(ChronoUnit.MILLIS);
            Instant expiresAt = now.plus(properties.uploadTtl());
            s.ctx().tx(() -> {
                s.bean(UploadStagingRepository.class).insert(new UploadStaging(
                        uploadId, attachmentId, 0, AuthorId.of(actor), opKey,
                        Objects.requireNonNull(declared.fileName()), Objects.requireNonNull(declared.mediaType()),
                        declared.size(), Sha256.of(declared.sha256()), 0L, 0L, 0L, null, s.bean(StorageKeys.class).next(),
                        keyId, UploadState.STAGING, expiresAt, now, now));
                return Boolean.TRUE;
            });

            Begun replayed = flow.begin(actor, replayCmd);
            assertThat(replayed.attachmentId()).isEqualTo(attachmentId);
            assertThat(replayed.files()).singleElement().satisfies(f -> {
                assertThat(f.seq()).isZero();
                assertThat(f.uploadId()).isEqualTo(uploadId);
            });
            assertThat(dir).as("idempotent replay must not create attachment directory").doesNotExist();

            // 4) Conflicting payload for the same operationKey fails ARTIFACT_OPERATION_CONFLICT without touching disk
            Expect.fails(() -> flow.begin(actor, Uploads.begin(opKey, Uploads.body(256, 56))),
                    ConflictCode.ARTIFACT_OPERATION_CONFLICT);
            assertThat(dir).as("conflicting replay must not create attachment directory").doesNotExist();
        } finally {
            fixture.close();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8020")
    @Test
    @DisplayName("ATA-039: a chunk with a margin that the disk cannot keep is refused with ARTIFACT_STORAGE_FULL and nothing is appended; the same call with the default margin passes")
    void ata039_chunkOnAFullDisk() throws Exception {
        StoreFixture fixture = StoreFixture.create();
        try {
            AttachmentStore refusing = fullStore(fixture);
            StorageKey key = fixture.storageKeys().next();
            byte[] chunk = Uploads.body(300, 53);

            assertThatThrownBy(() -> refusing.append(key, fixture.keyId(), 0, 0, chunk, Sha256.ofBytes(chunk)))
                    .isInstanceOfSatisfying(ConflictException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ConflictCode.ARTIFACT_STORAGE_FULL);
                        assertThat(failure.details().get("requestedBytes")).containsExactly(Long.toString(300 + 32));
                    });
            Path file = fixture.fileOf(key);
            assertThat(!Files.exists(file) || Files.size(file) == 0).as("nothing was appended").isTrue();

            long stored = fixture.store().append(key, fixture.keyId(), 0, 0, chunk, Sha256.ofBytes(chunk));
            assertThat(stored).as("the default margin of 64 MB leaves room on the disk of the test").isEqualTo(300 + 32);
        } finally {
            fixture.close();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8021")
    @Test
    @DisplayName("ATA-043: a begin before the attachment directory exists makes it (private) and measures its disk; a missing parent is made too (SFR-006); when it cannot be made (a regular file stands where a parent belongs) the answer is ARTIFACT_STORAGE_IO_ERROR, not a margin on another folder")
    void ata043_beginBeforeTheDirectoryExists() throws java.io.IOException {
        StoreFixture fixture = StoreFixture.create();
        try {
            Path directory = fixture.properties().directory();
            TestTrees.delete(directory);
            assertThat(directory).as("the folder of the installation is not there yet").doesNotExist();

            fixture.store().requireDiskSpace(600);

            assertThat(directory).as("the folder is made the way every write makes it").isDirectory();
            fixture.files().requireDirectory(directory);

            // changed by SFR-006: a missing parent is made too (the product makes its own folders); what cannot be made is a folder
            // below a regular file, and that is still the failure it is, with nothing measured on another folder
            Path aFile = Files.writeString(fixture.root().resolve("a-file"), "not a folder");
            Path belowAFile = aFile.resolve("data").resolve("attachments");
            AttachmentStore unreachable = AttachmentStore.create(
                    AttachmentSettings.properties(belowAFile, fixture.properties().keyDirectory(), fixture.keyId()), fixture.files(),
                    fixture.keys(), fixture.cipher());
            assertThatThrownBy(() -> unreachable.requireDiskSpace(600)).isInstanceOfSatisfying(InfrastructureException.class,
                    failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
            assertThat(aFile).as("the file is not replaced").hasContent("not a folder");

            Path noParent = fixture.root().resolve("no-such-parent").resolve("attachments");
            AttachmentStore parentMissing = AttachmentStore.create(
                    AttachmentSettings.properties(noParent, fixture.properties().keyDirectory(), fixture.keyId()), fixture.files(),
                    fixture.keys(), fixture.cipher());
            parentMissing.requireDiskSpace(600);
            assertThat(noParent).as("the parent and the folder are made").isDirectory();
        } finally {
            fixture.close();
        }
    }
}
