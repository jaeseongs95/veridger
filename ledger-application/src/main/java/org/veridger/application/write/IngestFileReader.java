// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.TestFileInput;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.database.repository.TestIngestRepository;

/**
 * Reads the stored chunks of an uploaded test file as one stream, outside any transaction, and checks that the bytes read are
 * the file that was declared: a file whose SHA-256 differs is refused ({@link IngestProblem#HASH_MISMATCH}) once it is read.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class IngestFileReader {

    /** What is done with the file as it is opened: its syntax and its content, decompressed. */
    @FunctionalInterface
    interface Body {
        void read(TestFileInput.Opened opened) throws IOException;
    }

    static void read(TestIngestStore store, List<TestIngestRepository.Chunk> chunks, TestIngestRepository.Ingest file,
            Body body) {
        List<TestIngestStore.Stored> stored = chunks.stream()
                .map(c -> new TestIngestStore.Stored(c.storageKey(), c.keyId())).toList();
        MessageDigest digest = sha256();
        try (InputStream raw = store.open(stored); DigestInputStream counted = new DigestInputStream(raw, digest);
                TestFileInput.Opened opened = TestFileInput.open(counted, file.byteSize())) {
            body.read(opened);
            counted.transferTo(OutputStream.nullOutputStream());
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        if (!Objects.equals(HexFormat.of().formatHex(digest.digest()), file.fileSha256())) {
            throw new IngestFormatException(IngestProblem.HASH_MISMATCH, 0);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
