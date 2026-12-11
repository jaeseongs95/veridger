// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.database.repository.AttachmentStorageRepository.StoredKeyStatus;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.database.repository.UploadStagingRepository.QuotaCounters;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

/**
 * Schema and repository checks for the four attachment bundle tables ({@code upload_staging}, {@code attachment},
 * {@code attachment_file}, {@code attachment_storage}): bundle uniqueness, conditional advance, bundle expiry extension,
 * highest-rev lookup, replacement detection, and ATA-033 primary key violation on {@code (attachment_id, seq, rev)}.
 */
@DatabaseTest
class AttachmentRepositoryTest {

    private static final AuthorId AUTHOR = AuthorId.of("claude:repo-test");
    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");
    private static final Sha256 SHA_A = Sha256.of("a".repeat(64));
    private static final Sha256 SHA_B = Sha256.of("b".repeat(64));

    private static UploadStaging staging(String id, String attachmentId, int seq, String opKey, StorageKey storageKey) {
        return new UploadStaging(id, attachmentId, seq, AUTHOR, opKey, "file-" + seq + ".txt", "text/plain",
                100L + seq, SHA_A, 0L, 0L, 0L, null, storageKey, "key-a", UploadState.STAGING,
                T0.plusSeconds(600), T0, T0);
    }

    @Test
    void bundleStagingTracksPerFileRowsExtendsBundleExpiryAndEnforcesOperationKeyUniqueness(LedgerTestContext ctx) {
        UploadStagingRepository uploads = ctx.bean(UploadStagingRepository.class);
        String bundleId = "aaaaaaaa-0000-0000-0000-000000000001";
        String up0 = "aaaaaaaa-0000-0000-0000-000000000010";
        String up1 = "aaaaaaaa-0000-0000-0000-000000000011";
        UploadStaging row0 = staging(up0, bundleId, 0, "op-bundle", StorageKey.of("1".repeat(32)));
        UploadStaging row1 = staging(up1, bundleId, 1, "op-bundle", StorageKey.of("2".repeat(32)));

        ctx.tx(() -> {
            uploads.insert(row0);
            uploads.insert(row1);
            return null;
        });

        assertThat(uploads.findByOwnerAndOperationKey(AUTHOR.value(), "op-bundle")).containsExactly(row0, row1);
        assertThat(uploads.findByAttachmentId(bundleId)).containsExactly(row0, row1);
        assertThat(uploads.countOpenBundles(AUTHOR.value())).isEqualTo(1L);
        assertThat(uploads.declaredOpenBytes()).isEqualTo(201L);

        Instant extended = T0.plusSeconds(700);
        Instant updated = T0.plusSeconds(100);
        assertThat(ctx.tx(() -> uploads.advance(up0, 0L, 128L, 100L, SHA_B, extended, updated))).isTrue();
        ctx.tx(() -> {
            uploads.extendBundle(bundleId, extended, updated);
            return null;
        });

        assertThat(uploads.findById(up1)).hasValueSatisfying(r -> assertThat(r.expiresAt()).isEqualTo(extended));
        assertThat(uploads.advance(up0, 0L, 128L, 100L, SHA_B, extended, updated))
                .as("stale next_sequence fails conditional advance").isFalse();

        // Duplicate (owner, operation_key, seq) violates uniqueness
        UploadStaging dup = staging("aaaaaaaa-0000-0000-0000-000000000012", "aaaaaaaa-0000-0000-0000-000000000099",
                0, "op-bundle", StorageKey.of("3".repeat(32)));
        assertThatThrownBy(() -> ctx.tx(() -> {
            uploads.insert(dup);
            return null;
        })).isInstanceOf(DuplicateKeyException.class);
    }

    /**
     * The totals and key lists read here (total bytes, files of a key, current key ids) cover the whole schema, so the
     * test runs on a schema of its own: rows that other tests leave in the shared schema would change them.
     */
    @Test
    void storageCopiesTrackCurrentRevisionAndReplacementGrace(Databases databases) {
        try (LedgerTestContext ctx = LedgerTestContext.create(databases)) {
            AttachmentRepository attachments = ctx.bean(AttachmentRepository.class);
            AttachmentFileRepository files = ctx.bean(AttachmentFileRepository.class);
            AttachmentStorageRepository storages = ctx.bean(AttachmentStorageRepository.class);
            UploadStagingRepository uploads = ctx.bean(UploadStagingRepository.class);
            String attachmentId = "bbbbbbbb-0000-0000-0000-000000000002";
            AttachmentStorage first = new AttachmentStorage(attachmentId, 0, 0, StorageKey.of("4".repeat(32)), "key-a",
                    T0);
            AttachmentStorage second = new AttachmentStorage(attachmentId, 0, 1, StorageKey.of("5".repeat(32)), "key-b",
                    T0.plusSeconds(30));

            ctx.tx(() -> {
                attachments.insert(new Attachment(attachmentId, AUTHOR, T0));
                files.insert(new AttachmentFile(attachmentId, 0, "report.md", "text/markdown", 120L, SHA_A));
                files.insert(new AttachmentFile(attachmentId, 1, "log.txt", "text/plain", 80L, SHA_B));
                storages.insert(first);
                storages.insert(new AttachmentStorage(attachmentId, 1, 0, StorageKey.of("6".repeat(32)), "key-a", T0));
                return null;
            });

            assertThat(files.ofAttachment(attachmentId)).hasSize(2);
            assertThat(files.totalBytes()).isEqualTo(200L);
            assertThat(storages.current(attachmentId, 0)).contains(first);
            assertThat(storages.currentFilesOfKey("key-a")).isEqualTo(2L);

            ctx.tx(() -> {
                storages.insert(second);
                return null;
            });

            assertThat(storages.current(attachmentId, 0)).contains(second);
            assertThat(storages.highestRev(attachmentId, 0)).isEqualTo(1);
            assertThat(storages.isReplaced(first.storageKey())).isTrue();
            assertThat(storages.isReplaced(second.storageKey())).isFalse();
            assertThat(storages.holdsStorageKey(first.storageKey())).isTrue();
            assertThat(uploads.holdsStorageKey(first.storageKey())).isFalse();
            assertThat(storages.currentKeyIds()).containsExactlyInAnyOrder("key-a", "key-b");
            assertThat(storages.replacedAt(first.storageKey())).contains(second.createdAt());
            assertThat(storages.replacedAt(second.storageKey())).isEmpty();
        }
    }

    /** ATA-033: two rekeys that read the same current copy insert the same (attachment_id, seq, rev); the second fails. */
    @Test
    void ata033_theSecondRekeyOfTheSameFileEndsWithThePrimaryKeyViolation(LedgerTestContext ctx) {
        AttachmentStorageRepository storages = ctx.bean(AttachmentStorageRepository.class);
        String attachmentId = "bbbbbbbb-0000-0000-0000-000000000003";
        ctx.tx(() -> {
            storages.insert(new AttachmentStorage(attachmentId, 0, 0, StorageKey.of("7".repeat(32)), "key-a", T0));
            storages.insert(new AttachmentStorage(attachmentId, 0, 1, StorageKey.of("8".repeat(32)), "key-b",
                    T0.plusSeconds(1)));
            return null;
        });
        AttachmentStorage loser = new AttachmentStorage(attachmentId, 0, 1, StorageKey.of("9".repeat(32)), "key-c",
                T0.plusSeconds(2));
        assertThatThrownBy(() -> ctx.tx(() -> {
            storages.insert(loser);
            return null;
        })).isInstanceOf(DuplicateKeyException.class);
        assertThat(storages.current(attachmentId, 0)).hasValueSatisfying(
                current -> assertThat(current.storageKey()).isEqualTo(StorageKey.of("8".repeat(32))));
    }

    /** (V27): the counters of the quota gate are changed by delta, replaced as a whole and refused below zero. */
    @Test
    @DisplayName("the quota counters change by delta, move bytes from open to kept and refuse a negative value")
    void theQuotaCountersChangeByDeltaAndStayNonNegative(LedgerTestContext ctx) {
        UploadStagingRepository uploads = ctx.bean(UploadStagingRepository.class);
        QuotaCounters start = uploads.quotaCounters();

        ctx.tx(() -> {
            uploads.addStagingBytes(300L);
            return null;
        });
        assertThat(uploads.quotaCounters()).isEqualTo(new QuotaCounters(start.stagingBytes() + 300L, start.keptBytes()));
        ctx.tx(() -> {
            uploads.moveStagingToKept(200L);
            return null;
        });
        assertThat(uploads.quotaCounters())
                .isEqualTo(new QuotaCounters(start.stagingBytes() + 100L, start.keptBytes() + 200L));

        assertThatThrownBy(() -> ctx.tx(() -> {
            uploads.addStagingBytes(-(start.stagingBytes() + 101L));
            return null;
        })).as("a counter below zero is refused by the CHECK of the schema").isInstanceOf(DataIntegrityViolationException.class);
        assertThat(uploads.quotaCounters()).as("and the refused change left nothing behind")
                .isEqualTo(new QuotaCounters(start.stagingBytes() + 100L, start.keptBytes() + 200L));

        ctx.tx(() -> {
            uploads.setQuotaCounters(start);
            return null;
        });
        assertThat(uploads.quotaCounters()).isEqualTo(start);
    }

    /**
     * the check reads the bundles in keyset pages of the primary key: the records after an id, the files and the current
     * copies of an id range (open below, closed above), the highest revision of each file.
     */
    @Test
    @DisplayName("the bundle records, the files and the current copies are read by keyset pages and id ranges of the primary key")
    void bundlesAreReadByKeysetPagesAndIdRanges(LedgerTestContext ctx) {
        AttachmentRepository attachments = ctx.bean(AttachmentRepository.class);
        AttachmentFileRepository files = ctx.bean(AttachmentFileRepository.class);
        AttachmentStorageRepository storages = ctx.bean(AttachmentStorageRepository.class);
        String before = "dddddddc-ffff-ffff-ffff-ffffffffffff";
        String[] ids = new String[4];
        ctx.tx(() -> {
            for (int i = 0; i < ids.length; i++) {
                ids[i] = "dddddddd-0000-0000-0000-00000000000" + (i + 1);
                attachments.insert(new Attachment(ids[i], AUTHOR, T0.plusSeconds(100 - i)));
                files.insert(new AttachmentFile(ids[i], 0, "a.txt", "text/plain", 10L + i, SHA_A));
                files.insert(new AttachmentFile(ids[i], 1, "b.txt", "text/plain", 20L + i, SHA_B));
                for (int seq = 0; seq < 2; seq++) {
                    storages.insert(new AttachmentStorage(ids[i], seq, 0, StorageKey.of(String.format("d%031x", i * 2 + seq)),
                            "key-a", T0));
                }
            }
            // the second file of the third bundle was rekeyed twice: its current copy is revision 2
            storages.insert(new AttachmentStorage(ids[2], 1, 1, StorageKey.of("de".repeat(16)), "key-b", T0.plusSeconds(1)));
            storages.insert(new AttachmentStorage(ids[2], 1, 2, StorageKey.of("df".repeat(16)), "key-c", T0.plusSeconds(2)));
            return null;
        });

        assertThat(attachments.pageAfter(before, 3)).extracting(Attachment::id).containsExactly(ids[0], ids[1], ids[2]);
        assertThat(attachments.pageAfter(ids[2], 3)).as("the page after the last id of a page continues with the next record")
                .extracting(Attachment::id).containsExactly(ids[3]);
        assertThat(attachments.pageAfter(ids[3], 3)).as("past the last record the page is empty").isEmpty();
        assertThat(attachments.pageAfter("", 1)).as("an empty id starts at the first record").hasSize(1);

        assertThat(files.inRange(before, ids[1])).extracting(f -> f.attachmentId() + "/" + f.seq())
                .as("the lower id is open, the upper id is closed, files are in key order")
                .containsExactly(ids[0] + "/0", ids[0] + "/1", ids[1] + "/0", ids[1] + "/1");
        assertThat(files.inRange(ids[1], ids[1])).isEmpty();
        assertThat(files.inRange(ids[1], ids[3])).extracting(AttachmentFile::attachmentId)
                .containsExactly(ids[2], ids[2], ids[3], ids[3]);

        assertThat(files.ofAttachments(null)).isEmpty();
        assertThat(files.ofAttachments(List.of())).isEmpty();
        assertThat(files.ofAttachments(List.of(" ", ""))).isEmpty();
        String missingAtt = "dddddddd-0000-0000-0000-000000000099";
        var grouped = files.ofAttachments(java.util.Arrays.asList(ids[0], ids[2], null, " ", missingAtt, ids[0]));
        assertThat(grouped.keySet()).containsExactly(ids[0], ids[2], missingAtt);
        assertThat(grouped.get(ids[0])).extracting(AttachmentFile::fileName).containsExactly("a.txt", "b.txt");
        assertThat(grouped.get(ids[2])).extracting(AttachmentFile::fileName).containsExactly("a.txt", "b.txt");
        assertThat(grouped.get(missingAtt)).isEmpty();

        assertThat(storages.currentsInRange(before, ids[3])).extracting(c -> c.attachmentId() + "/" + c.seq() + "/" + c.rev())
                .as("one current copy per file, the highest revision")
                .containsExactly(ids[0] + "/0/0", ids[0] + "/1/0", ids[1] + "/0/0", ids[1] + "/1/0", ids[2] + "/0/0",
                        ids[2] + "/1/2", ids[3] + "/0/0", ids[3] + "/1/0");
        assertThat(storages.currentsInRange(ids[2], ids[3])).extracting(AttachmentStorage::attachmentId)
                .containsExactly(ids[3], ids[3]);
        assertThat(storages.currentsInRange(ids[3], ids[3])).isEmpty();
    }

    @Test
    @DisplayName("batch storage key lookups resolve held keys, rows, current/replaced statuses, and staging keys")
    void batchStorageKeyLookupsResolveHeldRowsAndStatuses(LedgerTestContext ctx) {
        AttachmentStorageRepository storages = ctx.bean(AttachmentStorageRepository.class);
        UploadStagingRepository uploads = ctx.bean(UploadStagingRepository.class);
        String attId = "eeeeeeee-0000-0000-0000-000000000001";
        StorageKey rev0Key = StorageKey.of("a".repeat(32));
        StorageKey rev1Key = StorageKey.of("b".repeat(32));
        StorageKey gapRev0Key = StorageKey.of("c".repeat(32));
        StorageKey gapRev2Key = StorageKey.of("d".repeat(32));
        StorageKey stagingKey = StorageKey.of("e".repeat(32));
        StorageKey missingKey = StorageKey.of("f".repeat(32));

        AttachmentStorage rev0 = new AttachmentStorage(attId, 0, 0, rev0Key, "k1", T0);
        AttachmentStorage rev1 = new AttachmentStorage(attId, 0, 1, rev1Key, "k2", T0.plusSeconds(45));
        AttachmentStorage gapRev0 = new AttachmentStorage(attId, 1, 0, gapRev0Key, "k1", T0.plusSeconds(10));
        AttachmentStorage gapRev2 = new AttachmentStorage(attId, 1, 2, gapRev2Key, "k2", T0.plusSeconds(90));
        UploadStaging staged = staging("eeeeeeee-0000-0000-0000-000000000010",
                "eeeeeeee-0000-0000-0000-000000000002", 0, "batch-op", stagingKey);

        ctx.tx(() -> {
            storages.insert(rev0);
            storages.insert(rev1);
            storages.insert(gapRev0);
            storages.insert(gapRev2);
            uploads.insert(staged);
            return null;
        });

        assertThat(storages.heldStorageKeys(null)).isEmpty();
        assertThat(storages.heldStorageKeys(List.of())).isEmpty();
        assertThat(storages.byStorageKeys(null)).isEmpty();
        assertThat(storages.keyStatuses(null)).isEmpty();
        assertThat(uploads.heldStorageKeys(null)).isEmpty();
        assertThat(uploads.heldStorageKeys(List.of())).isEmpty();

        List<StorageKey> queryKeys = List.of(rev0Key, rev1Key, gapRev0Key, gapRev2Key, stagingKey, missingKey);
        assertThat(storages.heldStorageKeys(queryKeys))
                .containsExactlyInAnyOrder(rev0Key, rev1Key, gapRev0Key, gapRev2Key);
        assertThat(uploads.heldStorageKeys(queryKeys)).containsExactly(stagingKey);
        assertThat(storages.byStorageKeys(queryKeys))
                .containsEntry(rev0Key, rev0)
                .containsEntry(rev1Key, rev1)
                .containsEntry(gapRev0Key, gapRev0)
                .containsEntry(gapRev2Key, gapRev2)
                .doesNotContainKey(stagingKey)
                .doesNotContainKey(missingKey);
        assertThat(storages.keyStatuses(queryKeys))
                .containsEntry(rev0Key, new StoredKeyStatus(false, rev1.createdAt()))
                .containsEntry(rev1Key, new StoredKeyStatus(true, null))
                .containsEntry(gapRev0Key, new StoredKeyStatus(false, gapRev0.createdAt()))
                .containsEntry(gapRev2Key, new StoredKeyStatus(true, null))
                .doesNotContainKey(stagingKey)
                .doesNotContainKey(missingKey);

        assertThat(storages.currentsOfAttachment("eeeeeeee-0000-0000-0000-000000000099")).isEmpty();
        assertThat(storages.currentsOfAttachment(attId))
                .hasSize(2)
                .containsEntry(0, rev1)
                .containsEntry(1, gapRev2);
    }
}
