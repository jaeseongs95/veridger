// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Objects;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.springframework.stereotype.Component;

/**
 * The bytes of uploaded test files, kept apart from the attachments in {@code <attachment directory>/test-ingest} and encrypted the
 * same way. Each chunk is a file of its own (one segment and the end mark), so a chunk is written whole or not at all, a resent
 * chunk is a new file, and the purge deletes files one by one. Everything here is file I/O and is never called inside a
 * transaction.
 */
@Component
@ConditionalOnAttachments
public class TestIngestStore {

    /** The folder of the uploaded test files below the attachment directory. */
    public static final String FOLDER = "test-ingest";

    /** Where one stored chunk is: its storage key and the id of the key that encrypted it. */
    public record Stored(String storageKey, String keyId) {
    }

    private final AttachmentStore store;
    private final AttachmentKeys keys;
    private final StorageKeys storageKeys;

    public TestIngestStore(AttachmentStore store, AttachmentKeys keys, StorageKeys storageKeys) {
        this.store = store.folder(FOLDER);
        this.keys = keys;
        this.storageKeys = storageKeys;
    }

    /** Stores one chunk as a closed file of its own, or leaves no file when it cannot be written whole. */
    public Stored write(byte[] plain, Sha256 sha256) {
        StorageKey key = storageKeys.next();
        String keyId = keys.active().id();
        try {
            long stored = store.append(key, keyId, 0, 0, plain, sha256);
            store.finish(key, keyId, stored, 1, plain.length, sha256);
        } catch (LedgerException notStored) {
            discard(key, notStored);
            throw notStored;
        }
        return new Stored(key.hex(), keyId);
    }

    /** Deletes what is there of a chunk that no row names. The reaper finds by its age what could not be deleted here. */
    private void discard(StorageKey key, LedgerException notStored) {
        try {
            store.remove(key);
        } catch (InfrastructureException notRemoved) {
            notStored.addSuppressed(notRemoved);
        }
    }

    /** Deletes the file of a chunk; false when it was gone already. */
    public boolean remove(String storageKey) {
        return store.remove(StorageKey.of(storageKey));
    }

    /** Every stored chunk file with its time of last write. */
    public List<AttachmentStore.StoredFile> list() {
        return store.list();
    }

    /** The bytes of the chunks in their order as one stream that opens and checks one chunk at a time. */
    public InputStream open(List<Stored> chunks) {
        return new ChunkStream(chunks);
    }

    private final class ChunkStream extends InputStream {

        private final List<Stored> chunks;
        private int next;
        private byte[] current = new byte[0];
        private int position;

        ChunkStream(List<Stored> chunks) {
            this.chunks = List.copyOf(chunks);
        }

        private boolean fill() throws IOException {
            while (position >= current.length) {
                if (next >= chunks.size()) {
                    return false;
                }
                Stored chunk = chunks.get(next++);
                ByteArrayOutputStream plain = new ByteArrayOutputStream();
                store.stream(StorageKey.of(chunk.storageKey()), chunk.keyId(), plain);
                current = plain.toByteArray();
                position = 0;
            }
            return true;
        }

        @Override
        public int read() throws IOException {
            return fill() ? current[position++] & 0xff : -1;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, buffer.length);
            if (length == 0) {
                return 0;
            }
            if (!fill()) {
                return -1;
            }
            int count = Math.min(length, current.length - position);
            System.arraycopy(current, position, buffer, offset, count);
            position += count;
            return count;
        }
    }
}
