// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.write.TestIngestSteps.ChunkRecorded;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.springframework.stereotype.Component;

/**
 * Receives the chunks of a file of test results that {@code ledger_test_results} staged. Chunks come in order from 0; each is
 * checked against its SHA-256, kept encrypted as a file of its own (written outside any transaction) and then recorded. Sending
 * the last chunk again with the same bytes answers where the transfer stands, so a client that lost an answer resumes; any
 * other chunk out of order is refused. The grant {@code test_upload} of the author is checked again on every chunk. It opens
 * no transaction: each database step is one of {@link TestIngestSteps}.
 */
@Component
@ConditionalOnAttachments
public class TestIngestFlow {

    private final TestIngestSteps steps;
    private final TestIngestStore store;

    TestIngestFlow(TestIngestSteps steps, TestIngestStore store) {
        this.steps = steps;
        this.store = store;
    }

    /** Where the transfer of a staged file stands: its declared size and SHA-256, the bytes and chunks received. */
    public record Progress(String ingestId, String state, long size, String sha256, long received, int chunks) {
    }

    /** Where the transfer of the file stands, for its author. */
    public Progress progress(AuthorId owner, String ingestId) {
        return progress(owner, ingestId, null);
    }

    /** Where the transfer of the file stands, verifying CI credential liveness when {@code ciCredentialId} is present. */
    public Progress progress(AuthorId owner, String ingestId, @Nullable String ciCredentialId) {
        return steps.progress(owner, ingestId, ciCredentialId);
    }

    /** Receives chunk {@code sequence} of the file. */
    public Progress receive(AuthorId owner, String ingestId, long sequence, byte @Nullable [] plain,
            @Nullable String chunkSha256) {
        return receive(owner, ingestId, sequence, plain, chunkSha256, null);
    }

    /** Receives chunk {@code sequence} of the file, verifying CI credential liveness when {@code ciCredentialId} is present. */
    public Progress receive(AuthorId owner, String ingestId, long sequence, byte @Nullable [] plain,
            @Nullable String chunkSha256, @Nullable String ciCredentialId) {
        if (plain == null || plain.length < 1 || plain.length > AttachmentProperties.CHUNK_BYTES) {
            throw ValidationException.invalid("file", ValidationReason.OUT_OF_RANGE, "1",
                    Integer.toString(AttachmentProperties.CHUNK_BYTES));
        }
        Sha256 sha = chunkSha(chunkSha256);
        if (!Objects.equals(Sha256.ofBytes(plain), sha)) {
            throw new ConflictException(ConflictCode.CHUNK_HASH_MISMATCH, List.of());
        }
        Progress planned = steps.plan(owner, ingestId, sequence, plain.length, sha, ciCredentialId);
        if (planned.chunks() > sequence) {
            return planned;
        }
        TestIngestStore.Stored stored = store.write(plain, sha);
        ChunkRecorded recorded;
        try {
            recorded = steps.record(owner, ingestId, sequence, plain.length, sha, stored, ciCredentialId);
        } catch (LedgerException refused) {
            // refused by a step before its commit: no row names the file. Any other failure may have come at the commit, whose
            // outcome is not known, so the file stays; one that no row names is deleted by the reaper once it is old.
            store.remove(stored.storageKey());
            throw refused;
        }
        if (!recorded.kept()) {
            store.remove(stored.storageKey());
        }
        return recorded.progress();
    }

    private static Sha256 chunkSha(@Nullable String raw) {
        if (raw == null) {
            throw ValidationException.invalid("chunkSha256", ValidationReason.REQUIRED);
        }
        try {
            return Sha256.of(raw);
        } catch (ValidationException invalid) {
            throw ValidationException.invalid("chunkSha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, invalid, "64");
        }
    }
}
