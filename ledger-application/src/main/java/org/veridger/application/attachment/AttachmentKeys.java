// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * The key files of the attachments: one file of 32 random bytes (AES-256) per key, named by its key id, in the key directory
 * (outside the attachment directory, private to the service account). A file is written with the key that
 * {@code ledger.attachments.active-key-id} names and read with the key its row names, so a key is replaced by creating a new
 * key file and changing the setting; an old key stays while rows use it. A key is never logged, stored in the database or put
 * into a message: a failure names the key id only.
 */
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor
public class AttachmentKeys {

    /** A key and its id; the text of the record never shows the key. */
    public record Key(String id, SecretKey secret) {

        @Override
        public String toString() {
            return "Key[" + id + ", hidden]";
        }
    }

    /** Where uploads were sent to besides the attachment directory: no key may be there either. */
    @FunctionalInterface
    public interface UploadPlaces {
        List<Path> registeredPaths();
    }

    private static final int KEY_BYTES = 32;
    private static final int KEY_ID_RANDOM_BYTES = 8;
    private static final Pattern KEY_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final String PREFIX = "key-";

    private final AttachmentProperties properties;
    private final PrivateFiles files;
    @Qualifier(LedgerIdConfiguration.RANDOM)
    private final SecureRandom random;
    private final UploadPlaces places;

    /** The key that new uploads are written with. */
    public Key active() {
        return byId(properties.activeKeyId());
    }

    /**
     * The key of a key id (the name of its file).
     *
     * @throws InfrastructureException ARTIFACT_KEY_MISSING when there is no usable key: the file is not there, is empty or has not
     *         the length of a key; ARTIFACT_STORAGE_UNSAFE when the path is not a regular file (a link is followed), the key
     *         folder is not a directory or the file lies in the attachment directory, in a folder that the owner can select
     *         for the files (allowed-directories) or in one that uploads were sent to; ARTIFACT_STORAGE_IO_ERROR when the file
     *         or one of these folders cannot be
     *         looked at or read, which says nothing of whether it is there. Who else may reach the file or its folder is not looked at.
     */
    public Key byId(@Nullable String keyId) {
        return read(keyId, places.registeredPaths());
    }

    private Key read(@Nullable String keyId, Collection<Path> uploadPlaces) {
        Path file = fileOf(keyId);
        String validKeyId = Objects.requireNonNull(keyId);
        if (!isPresent(file)) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_KEY_MISSING, List.of(validKeyId));
        }
        files.requireDirectory(properties.keyDirectory());
        requireOutsideTheStorage(file, uploadPlaces);
        byte[] bytes = new byte[KEY_BYTES];
        try (FileChannel channel = files.openKeyFile(file)) {
            // no usable key (edition 11 of the design): an empty file or a file that has not the length of a key is a missing key
            if (channel.size() != KEY_BYTES) {
                throw new InfrastructureException(InfrastructureCode.ARTIFACT_KEY_MISSING, List.of(validKeyId));
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) {
                    throw new InfrastructureException(InfrastructureCode.ARTIFACT_KEY_MISSING, List.of(validKeyId));
                }
            }
            return new Key(validKeyId, new SecretKeySpec(bytes, "AES"));
        } catch (IOException failure) {
            throw storageFailure(failure);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /**
     * Creates a new key file (owner only, 256 random bits) and returns its key id. The setting {@code active-key-id} is not
     * changed: the owner does that, and until then the key is only kept. The file has its name only once it is written in full
     * ({@link PrivateFiles#writeNewKeyFile}), so no empty or short key file is left for a later start to read as a missing key.
     */
    public String create() {
        // looked at before the folder is made, so that a refusal leaves no folder in the storage, and again once it is there
        List<Path> uploadPlaces = places.registeredPaths();
        requireOutsideTheStorage(properties.keyDirectory(), uploadPlaces);
        files.ensureDirectory(properties.keyDirectory());
        requireOutsideTheStorage(properties.keyDirectory(), uploadPlaces);
        byte[] bytes = new byte[KEY_BYTES];
        random.nextBytes(bytes);
        String keyId = PREFIX + HexFormat.of().formatHex(keyIdRandom());
        try {
            files.writeNewKeyFile(fileOf(keyId), bytes);
            return keyId;
        } catch (IOException failure) {
            throw storageFailure(failure);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /**
     * A key folder or a key file, once its links are followed, is in no folder that holds the files, that the owner can select
     * for them or that uploads were sent to.
     */
    private void requireOutsideTheStorage(Path keys, Collection<Path> uploadPlaces) {
        files.requireOutside(keys, properties.directory());
        properties.allowedDirectories().forEach(selectable -> files.requireOutside(keys, selectable));
        uploadPlaces.forEach(place -> files.requireOutside(keys, place));
    }

    /** Whether something stands at {@code path}; a path that cannot be looked at is a failure of the storage, not a missing one. */
    private static boolean isPresent(Path path) {
        try {
            return PrivateFiles.isPresent(path);
        } catch (IOException failure) {
            throw storageFailure(failure);
        }
    }

    private static InfrastructureException storageFailure(IOException failure) {
        return new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR,
                List.of(failure.getClass().getSimpleName()), failure);
    }

    /**
     * The start check of the keys: the key directory, when it is there, is a directory (a file where it belongs is
     * ARTIFACT_STORAGE_UNSAFE), and every key id in the list has its key file (the active key too). The server does not make the key
     * folder or a key: {@code prepare-host} makes the folder and {@code setup} the key (design 4.3), so a missing key folder is "no
     * usable key" (ARTIFACT_KEY_MISSING naming the key id only), the answer of a missing key file, and a start that stops. The
     * key folder and every key file are outside the attachment directory, the folders that the owner can select
     * (allowed-directories) and the {@code uploadPlaces} that uploads were sent to: the settings may have changed since a place
     * was selected.
     */
    public void requirePresent(Collection<String> keyIds, Collection<Path> uploadPlaces) {
        requireOutsideTheStorage(properties.keyDirectory(), uploadPlaces);
        if (isPresent(properties.keyDirectory())) {
            files.requireDirectory(properties.keyDirectory());
        }
        read(properties.activeKeyId(), uploadPlaces);
        for (String keyId : keyIds) {
            read(keyId, uploadPlaces);
        }
    }

    private byte[] keyIdRandom() {
        byte[] bytes = new byte[KEY_ID_RANDOM_BYTES];
        random.nextBytes(bytes);
        return bytes;
    }

    private Path fileOf(@Nullable String keyId) {
        if (keyId == null || !KEY_ID.matcher(keyId).matches()) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_KEY_MISSING, List.of(ErrorPhrase.NOT_A_KEY_ID.text()));
        }
        return properties.keyDirectory().resolve(keyId);
    }
}
