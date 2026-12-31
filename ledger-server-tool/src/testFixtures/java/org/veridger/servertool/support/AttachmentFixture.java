// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.unit.DataSize;
import org.veridger.application.ServiceAccountProperties;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.attachment.SegmentCipher;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.files.WindowsServiceAccount;

/**
 * The attachment folder and the key folder of a CLI test, made with the real storage classes of the application (the ones the
 * commands use). A test can put files and keys where a server would have put them and look at what a command did to
 * them. The folders are {@code <root>/data} and {@code <root>/keys}; the first key is created at construction and is the key of
 * the files this fixture writes.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class AttachmentFixture {

    /** A finished file as the server would have stored it: its storage key, the size and the SHA-256 of the plain bytes. */
    public record Stored(StorageKey key, long size, Sha256 sha256) {
    }

    @Getter
    private final Path directory;
    @Getter
    private final Path keyDirectory;
    /** The id of the first key, the one the files of this fixture are written with. */
    @Getter
    private final String keyId;
    private final AttachmentStore store;
    private final StorageKeys storageKeys;
    private final PrivateFiles files;

    /** The folders below {@code root} (which exists) with the first key. */
    public static AttachmentFixture in(Path root) {
        Path directory = root.resolve("data");
        Path keyDirectory = root.resolve("keys");
        SecureRandom random = new SecureRandom();
        String first;
        try (AnnotationConfigApplicationContext context = context(properties(directory, keyDirectory, "first"), random)) {
            first = context.getBean(AttachmentKeys.class).create();
        }
        AttachmentStore store;
        PrivateFiles files;
        try (AnnotationConfigApplicationContext context = context(properties(directory, keyDirectory, first), random)) {
            store = context.getBean(AttachmentStore.class);
            files = context.getBean(PrivateFiles.class);
        }
        store.prepare();
        return new AttachmentFixture(directory, keyDirectory, first, store, new StorageKeys(random), files);
    }

    /** The attachment components as a container assembles them; the store is made by the product's factory. */
    private static AnnotationConfigApplicationContext context(AttachmentProperties properties, SecureRandom random) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        // the components are made only when the folder of the attachments is configured (ConditionalOnAttachments)
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("attachments",
                Map.of("ledger.attachments.directory", properties.directory().toString())));
        context.registerBean(AttachmentProperties.class, () -> properties);
        context.registerBean(ServiceAccountProperties.class,
                () -> new ServiceAccountProperties(WindowsServiceAccount.LOCAL_SERVICE, ""));
        context.registerBean(PrivateFiles.class);
        context.registerBean(AttachmentKeys.class, properties, random, (AttachmentKeys.UploadPlaces) List::of);
        context.registerBean(SegmentCipher.class, random);
        context.registerBean(AttachmentStore.class, () -> AttachmentStore.create(properties,
                context.getBean(PrivateFiles.class), context.getBean(AttachmentKeys.class), context.getBean(SegmentCipher.class)));
        context.refresh();
        return context;
    }

    private static AttachmentProperties properties(Path directory, Path keyDirectory, String activeKeyId) {
        return new AttachmentProperties(directory, keyDirectory, activeKeyId, DataSize.ofMegabytes(64),
                DataSize.ofMegabytes(512), DataSize.ofGigabytes(10), DataSize.ofMegabytes(64), Duration.ofMinutes(10), Duration.ofHours(24),
                Duration.ofMinutes(1), List.of());
    }

    /** A storage key that no file has. */
    public StorageKey newStorageKey() {
        return storageKeys.next();
    }

    /** Writes a finished file (one chunk and the end mark) with the first key, as the upload of a server leaves it. */
    public Stored write(byte[] body) {
        StorageKey key = storageKeys.next();
        Sha256 sha256 = Sha256.ofBytes(body);
        long stored = store.append(key, keyId, 0, 0, body, sha256);
        store.finish(key, keyId, stored, 1, body.length, sha256);
        return new Stored(key, body.length, sha256);
    }

    /** Writes a file that was never finished (no end mark): it does not pass the check of an attachment. */
    public StorageKey writeUnfinished(byte[] body) {
        StorageKey key = storageKeys.next();
        store.append(key, keyId, 0, 0, body, Sha256.ofBytes(body));
        return key;
    }

    /** What the whole file holds after every tag was checked (the key file of {@code withKeyId} has to be in the key folder). */
    public AttachmentStore.Content verify(StorageKey key, String withKeyId) {
        return store.verify(key, withKeyId);
    }

    /** The place of a file in the attachment folder. */
    public Path fileOf(StorageKey key) {
        return directory.resolve(key.folder()).resolve(key.hex());
    }

    /** The place of a file in the quarantine folder. */
    public Path quarantinedOf(StorageKey key) {
        return directory.resolve("orphans").resolve(key.hex());
    }

    /** Sets the time of the last write of a file in its place. */
    public void touch(StorageKey key, Instant lastModified) {
        try {
            Files.setLastModifiedTime(fileOf(key), FileTime.from(lastModified));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** The number of files in the quarantine folder. */
    public int quarantined() {
        try (Stream<Path> found = Files.list(directory.resolve("orphans"))) {
            return (int) found.count();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** The names (the key ids) of the key files. */
    public Set<String> keyFileNames() {
        try (Stream<Path> found = Files.list(keyDirectory)) {
            return new TreeSet<>(found.map(path -> path.getFileName().toString()).toList());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** The bytes of a key file (a test of the secrecy of the output compares them with it). */
    public byte[] keyBytes(String id) {
        try {
            return Files.readAllBytes(keyDirectory.resolve(id));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Requires that only the account of the test can use the key file (the rule of the product, one place). */
    public void requirePrivateKeyFile(String id) {
        files.requireFile(keyDirectory.resolve(id));
    }

    /** The key ids that are in the key folder and are not in {@code known}. */
    public List<String> newKeys(Set<String> known) {
        return keyFileNames().stream().filter(name -> !known.contains(name)).toList();
    }
}
