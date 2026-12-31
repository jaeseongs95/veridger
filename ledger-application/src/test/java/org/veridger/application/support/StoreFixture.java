// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.attachment.SegmentCipher;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;

/**
 * The attachment storage built by hand on a temporary folder, without Spring and without a database (the unit tests of the storage,
 * the cipher and the keys): the real components, wired the way the context wires them, with one key already made.
 */
public record StoreFixture(Path root, AttachmentProperties properties, PrivateFiles files, AttachmentKeys keys,
        SegmentCipher cipher, AttachmentStore store, StorageKeys storageKeys, String keyId) {

    /** A file that was written and finished: its name, the key it was written with and the plain bytes. */
    public record Written(StorageKey key, String keyId, byte[] plain) {
    }

    public static StoreFixture create() {
        Path root = TestTrees.create("ledger-store-test-");
        Path directory = root.resolve("attachments");
        Path keyDirectory = root.resolve("keys");
        SecureRandom random = new SecureRandom();
        AttachmentKeys.UploadPlaces noUploads = List::of;
        AttachmentProperties initial = AttachmentSettings.properties(directory, keyDirectory, "to-be-created");
        String keyId = TestBeans.assemble(AttachmentKeys.class, List.of(initial, ServiceAccounts.DEFAULT, random, noUploads)).create();
        AttachmentProperties properties = AttachmentSettings.properties(directory, keyDirectory, keyId);
        PrivateFiles files;
        AttachmentKeys keys;
        SegmentCipher cipher;
        StorageKeys storageKeys;
        try (AnnotationConfigApplicationContext context = TestBeans.context(List.of(properties, ServiceAccounts.DEFAULT, random,
                noUploads), TestBeans.ATTACHMENT_FILES)) {
            files = context.getBean(PrivateFiles.class);
            keys = context.getBean(AttachmentKeys.class);
            cipher = context.getBean(SegmentCipher.class);
            storageKeys = context.getBean(StorageKeys.class);
        }
        AttachmentStore store = AttachmentStore.create(properties, files, keys, cipher);
        store.prepare();
        return new StoreFixture(root, properties, files, keys, cipher, store, storageKeys, keyId);
    }

    /** Makes one more key file (the active key does not change). */
    public String newKey() {
        return keys.create();
    }

    /** Appends every chunk as one segment, then finishes the file (end mark, read only), the way the upload flow does. */
    public Written write(String writtenWith, byte[]... chunks) {
        StorageKey key = storageKeys.next();
        long stored = 0;
        long sequence = 0;
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (byte[] chunk : chunks) {
            stored = store.append(key, writtenWith, stored, sequence, chunk, Sha256.ofBytes(chunk));
            sequence++;
            all.writeBytes(chunk);
        }
        byte[] plain = all.toByteArray();
        store.finish(key, writtenWith, stored, sequence, plain.length, Sha256.ofBytes(plain));
        return new Written(key, writtenWith, plain);
    }

    /** Where the file of the key is on the disk. */
    public Path fileOf(StorageKey key) {
        return properties.directory().resolve(key.folder()).resolve(key.hex());
    }

    /** Removes the temporary folder. */
    public void close() {
        TestTrees.delete(root);
    }
}
