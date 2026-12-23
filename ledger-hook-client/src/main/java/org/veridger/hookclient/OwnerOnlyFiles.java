// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.files.FileProtection;
import org.veridger.files.PathGuards;

/**
 * Creates the folders and files of the state folder so that no other account can reach them. The protection is the one of
 * {@link FileProtection}, the owner-only code the repository already has for secrets, attachments and session keys, chosen by
 * what the file system can do and never by the name of the operating system: POSIX permissions ({@code rwx------},
 * {@code rw-------}) where the file system has the POSIX view, an ACL with one entry for the current account where it has the
 * ACL view, nothing to set where it has neither (the default protection of the user profile applies).
 *
 * <p>Every new folder and file is given the protection at creation and is checked before any content is written; a path that is
 * still open to others after that is refused. A folder or file that exists is used as it is: who owns it is not looked at (the
 * personal edition trusts the whole PC, as the key store does).
 */
public final class OwnerOnlyFiles {

    private final FileProtection protection;

    public OwnerOnlyFiles(FileProtection protection) {
        this.protection = protection;
    }

    /**
     * The protection, for the account {@code userName}, of what is made in {@code folder}: chosen by the volume that holds the
     * folder (or would hold it), not by the file system as a whole.
     *
     * @throws IOException if the volume has ACLs and the account is not known to it or none was given, or the volume is not known
     */
    public static OwnerOnlyFiles forFolder(Path folder, @Nullable String userName) throws IOException {
        // the choice is the one of ledger-files (FileProtection.select); the account is asked for only on a volume with ACLs.
        // No lambda: the light client starts once per call of a host and a lambda costs an invokedynamic bootstrap.
        Optional<FileProtection> chosen = FileProtection.select(folder, new Account(userName));
        return new OwnerOnlyFiles(chosen.orElse(new FileProtection.Unprotected()));
    }

    /** The ACL of the account {@code userName} on a file system with ACLs. */
    private record Account(@Nullable String userName) implements FileProtection.AclChoice {

        @Override
        public FileProtection.Acl on(FileSystem fileSystem) throws IOException {
            if (userName == null || userName.isBlank()) {
                throw new IOException("the account that owns the state folder is not known");
            }
            UserPrincipal owner = fileSystem.getUserPrincipalLookupService().lookupPrincipalByName(userName);
            return new FileProtection.Acl(owner);
        }
    }

    /** The protection that this instance gives to what it creates (the choice of {@code ledger-files}). */
    FileProtection protection() {
        return protection;
    }

    /**
     * The folder and the parents that are missing, each given the protection at creation. A path whose {@code ..} steps back over
     * a link is refused, and a new folder that could not be made private is deleted again: the next call would use it as it is.
     */
    public void createDirectories(Path directory) throws IOException {
        PathGuards.requirePlainStepsBack(directory);
        Path normalized = directory.toAbsolutePath().normalize();
        if (existingDirectory(normalized)) {
            return;
        }
        List<Path> missing = new ArrayList<>();
        Path current = normalized;
        while (current != null && !Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            missing.add(current);
            current = current.getParent();
        }
        for (int i = missing.size() - 1; i >= 0; i--) {
            Path next = missing.get(i);
            try {
                Files.createDirectory(next, protection.directoryAttributes());
            } catch (FileAlreadyExistsException existing) {
                if (!Files.isDirectory(next, LinkOption.NOFOLLOW_LINKS)) {
                    throw existing;
                }
                continue;
            }
            try {
                require(next);
            } catch (IOException failure) {
                deleteQuietly(next, failure);
                throw failure;
            }
        }
    }

    private static boolean existingDirectory(Path path) throws IOException {
        try {
            if (Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isDirectory()) {
                return true;
            }
            throw new FileAlreadyExistsException(path.toString());
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    /** A new file with this content; the protection is certain before the first byte is written. */
    public void writeNew(Path file, byte[] content) throws IOException {
        FileChannel channel = FileChannel.open(file, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                protection.fileAttributes());
        try {
            try (FileChannel open = channel) {
                require(file);
                ByteBuffer remaining = ByteBuffer.wrap(content);
                long written = 0;
                while (written < content.length) {
                    written += open.write(remaining);
                }
            }
        } catch (IOException failure) {
            deleteQuietly(file, failure);
            throw failure;
        }
    }

    /** The file opened for writing, created owner-only if it is missing: the channel that holds a lock. */
    public FileChannel openLockFile(Path file) throws IOException {
        try {
            FileChannel created = FileChannel.open(file, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                    protection.fileAttributes());
            try {
                require(file);
            } catch (IOException failure) {
                closeQuietly(created, failure);
                deleteQuietly(file, failure);
                throw failure;
            }
            return created;
        } catch (FileAlreadyExistsException existing) {
            return FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        }
    }

    /** Creates an empty owner-only file at this path if there is none, and answers whether this call created it. */
    public boolean createIfMissing(Path file) throws IOException {
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            writeNew(file, new byte[0]);
            return true;
        } catch (FileAlreadyExistsException existing) {
            // another process made it between the check and the creation: it is used as it is
            return false;
        }
    }

    private void require(Path path) throws IOException {
        if (protection.settle(path, true).isPresent()) {
            throw new IOException("the state of the resident hook program could not be made private to its owner");
        }
    }

    private static void closeQuietly(FileChannel channel, IOException primary) {
        try {
            channel.close();
        } catch (IOException closeFailure) {
            primary.addSuppressed(closeFailure);
        }
    }

    private static void deleteQuietly(Path file, IOException primary) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException deleteFailure) {
            primary.addSuppressed(deleteFailure);
        }
    }
}
