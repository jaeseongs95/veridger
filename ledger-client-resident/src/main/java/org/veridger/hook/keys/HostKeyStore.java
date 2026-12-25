// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.veridger.hook.keys.HostKeyException.Reason;
import org.veridger.hook.resident.ResidentAccountProperties;

/**
 * The Ed25519 key pairs of this PC account, one file per MCP server in one folder. This package is the only place of the
 * hook that uses file system APIs for keys. The store finds the folder and orders the steps; each step is a class of its
 * own, which is the reason that changes it: {@link HostKeyFile} (the name and the content of the file), {@link Protection}
 * (the owner-only access of the folder and the files it creates), {@link KeyFileReader} (open and read an existing file) and
 * {@link KeyFileWriter} (create a new file without a race).
 *
 * <p>Why per server: the hook signs for the MCP server named in the host tool name, and the owner registers the public
 * key of each server separately, so a signature made for one server (the test server, a look-alike server) never verifies on
 * another: a key registered on one server is simply another key than the one of the other.
 *
 * <p>An existing file is read and checked for its kind and its format only (who may reach it and who owns it is not looked at,
 * a link is followed); it is never overwritten, repaired or deleted. A missing file is created with a new key pair; if another
 * process created it in the meantime, the file of that process is read.
 */
@Component
@Slf4j
public final class HostKeyStore {

    private final KeyFolder folder;
    private final @Nullable String userName;
    private final KeyFileReader reader;

    /** The store of the application: the folder and the account that the settings name. */
    @Autowired
    HostKeyStore(KeyStoreProperties properties, ResidentAccountProperties account, KeyFileReader reader) {
        this(properties.folder(), account.userName(), reader);
    }

    /**
     * A store in this folder, for the key files of the operating system account {@code userName}; nothing is created
     * before the first {@link #load}. A folder that is not usable does not fail here: every {@link #load} of that store
     * refuses with {@link Reason#FOLDER_UNAVAILABLE}, so the hook can answer the host.
     */
    public HostKeyStore(KeyFolder folder, @Nullable String userName) {
        this(folder, userName, new KeyFileReader());
    }

    private HostKeyStore(KeyFolder folder, @Nullable String userName, KeyFileReader reader) {
        this.folder = Objects.requireNonNull(folder, "folder");
        this.userName = userName;
        this.reader = reader;
    }

    /**
     * The key pair of this PC account for the server: the one in the key folder, or a new one that is stored there first.
     *
     * <p>One call at a time in a process: the resident program answers calls at the same moment, and the first calls for a
     * new server arrive together. The key file is created and then written, and a call that read it between the two steps
     * found an empty file ({@code CORRUPT}) and was refused. The calls take turns instead; a load is one small read, so
     * nothing waits long. Processes of other programs on the same folder are still covered by {@code CREATE_NEW}
     * ({@link KeyFileWriter}).
     *
     * @throws HostKeyException when the folder or the file cannot be used; the message holds no key material
     */
    public synchronized HostKey load(String server) {
        HostKeyFile keyFile = new HostKeyFile(server);
        Path directory = directory();
        try {
            Path file = directory.resolve(keyFile.fileName());
            if (Files.isDirectory(directory) && Files.exists(file)) {
                return read(file, keyFile);
            }
            Protection protection = Protection.of(directory, userName);
            prepareDirectory(directory, protection);
            if (Files.exists(file)) {
                return read(file, keyFile);
            }
            return create(new KeyFileWriter(protection), file, keyFile);
        } catch (IOException failure) {
            throw new HostKeyException(Reason.IO_FAILED, failure);
        }
    }

    /**
     * The key pair of this PC account with this fingerprint ({@link HostKey#keyId}), for whichever server it is; nothing is created.
     * A key file that cannot be used is no key: it does not stand in the way of the others. The calls of {@link #load} do not
     * wait for this one: whoever knows the fingerprint of a key has seen its file complete.
     *
     * @throws HostKeyException when the folder cannot be read
     */
    public Optional<HostKey> find(String keyId) {
        Path directory = directory();
        if (!Files.isDirectory(directory)) {
            return Optional.empty();
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*" + HostKeyFile.FILE_SUFFIX)) {
            for (Path file : files) {
                Optional<HostKey> found = usable(file).filter(key -> Objects.equals(keyId, key.keyId()));
                if (found.isPresent()) {
                    return found;
                }
            }
            return Optional.empty();
        } catch (IOException | DirectoryIteratorException failure) {
            throw new HostKeyException(Reason.IO_FAILED, failure);
        }
    }

    /** The key that {@link #load} would give from this file: the file has the name of the server that it names. */
    private Optional<HostKey> usable(Path file) {
        try {
            byte[] content = reader.read(file);
            try {
                HostKeyFile keyFile = HostKeyFile.named(content);
                return file.endsWith(keyFile.fileName()) ? Optional.of(keyFile.parse(content)) : Optional.empty();
            } finally {
                Arrays.fill(content, (byte) 0);
            }
        } catch (IOException | HostKeyException unusable) {
            LOG.debug("a file of the key folder is no usable key", unusable);
            return Optional.empty();
        }
    }

    /** The folder, or the refusal that says why there is none. */
    private Path directory() {
        return switch (folder) {
            case KeyFolder.Usable usable -> usable.directory();
            case KeyFolder.Unconfigured _ -> throw new HostKeyException(Reason.FOLDER_UNAVAILABLE);
            case KeyFolder.Rejected rejected -> throw new HostKeyException(Reason.FOLDER_UNAVAILABLE, rejected.cause());
        };
    }

    private static void prepareDirectory(Path directory, Protection protection) throws IOException {
        if (!Files.exists(directory)) {
            // parents that are created here get the same owner-only protection, given at creation
            Files.createDirectories(directory, protection.folderAttributes());
            protection.settle(directory);
        }
        // an existing folder is used as it is (a link is followed): who may reach it and who owns it is not looked at
        if (!Files.isDirectory(directory)) {
            throw new HostKeyException(Reason.FOLDER_UNAVAILABLE);
        }
    }

    private HostKey read(Path file, HostKeyFile keyFile) throws IOException {
        byte[] content = reader.read(file);
        try {
            return keyFile.parse(content);
        } finally {
            Arrays.fill(content, (byte) 0);
        }
    }

    private HostKey create(KeyFileWriter writer, Path file, HostKeyFile keyFile) throws IOException {
        KeyPair pair = keyFile.newKeyPair();
        byte[] content = keyFile.encode(pair);
        try {
            if (writer.createNew(file, content)) {
                return keyFile.key(pair);
            }
        } finally {
            Arrays.fill(content, (byte) 0);
        }
        // another hook process created the file after the check in load: its key is the key of this PC for the server
        return read(file, keyFile);
    }
}
