// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.FileProtection;
import org.veridger.files.OwnedPath;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;

/**
 * Creates the folders and files of the state folder so that no other account can reach them. The protection is the one of
 * {@link FileProtection}, the owner-only code the repository already has for secrets, attachments and session keys, chosen by
 * what the file system can do and never by the name of the operating system: POSIX permissions ({@code rwx------},
 * {@code rw-------}) where the file system has the POSIX view, an ACL with one entry for the current account where it has the
 * ACL view, nothing to set where it has neither (the default protection of the user profile applies).
 *
 * <p>Every new folder and file is given the protection at creation and is checked before any content is written; a path that is
 * still open to others after that is refused. A folder or file that is already there is used only when it is the account's own
 * and no other account can change it ({@link OwnedPath}): what another account prepared is refused, never taken over.
 */
@RequiredArgsConstructor
public final class OwnerOnlyFiles {

    private static final int COPY_BYTES = 64 * 1024;

    /** The protection that this instance gives to what it creates (the choice of {@code ledger-files}). */
    @Getter(AccessLevel.PACKAGE)
    private final FileProtection protection;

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

    /**
     * The folder {@code directory} and the parents that are missing, each given the protection at creation. A path whose {@code ..}
     * steps back over a link is refused, and a new folder that could not be made private is deleted again. The folder itself is the
     * account's own when it is already there; the nearest folder above it that is there is the caller's choice and not looked at.
     */
    public void createDirectories(Path directory) throws IOException {
        PathGuards.requirePlainStepsBack(directory);
        Path normalized = directory.toAbsolutePath().normalize();
        List<Path> missing = new ArrayList<>();
        Path current = normalized;
        while (current != null && !Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            missing.add(current);
            current = current.getParent();
        }
        if (missing.isEmpty()) {
            requireOwnDirectory(normalized);
        }
        for (int i = missing.size() - 1; i >= 0; i--) {
            createDirectory(missing.get(i));
        }
    }

    /**
     * {@link #createDirectories} for a folder below {@code home}: every folder between the two that is already there is the
     * account's own too, so nobody can put another folder in the place of one of them. The home itself is the choice of the
     * account and may be reached through a link; it is made when it is missing.
     */
    void createDirectoriesBelow(Path home, Path directory) throws IOException {
        if (!Files.isDirectory(home)) {
            createDirectories(home);
        }
        Path current = home;
        for (Path name : home.relativize(directory)) {
            current = current.resolve(name);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                requireOwnDirectory(current);
            } else {
                createDirectory(current);
            }
        }
    }

    private void createDirectory(Path directory) throws IOException {
        Path made = PinnedDirectory.real(directory);
        try {
            Files.createDirectory(directory, protection.directoryAttributes());
        } catch (FileAlreadyExistsException another) {
            // another process made it between the look and the creation
            requireOwnDirectory(directory);
            return;
        }
        try {
            require(directory);
        } catch (IOException failure) {
            deleteQuietly(made, failure);
            throw failure;
        }
    }

    private static void requireOwnDirectory(Path directory) throws IOException {
        if (!PathGuards.requireNotLink(directory).isDirectory()) {
            throw new FileAlreadyExistsException(directory.toString());
        }
        OwnedPath.require(directory);
    }

    /** A new file with this content; the protection is certain before the first byte is written. */
    public void writeNew(Path file, byte[] content) throws IOException {
        writeNew(file, new ByteArrayInputStream(content));
    }

    /** As {@link #writeNew(Path, byte[])}, a copy of {@code source}, which is never held in memory as a whole. */
    void copyNew(Path source, Path file) throws IOException {
        try (InputStream content = Files.newInputStream(source)) {
            writeNew(file, content);
        }
    }

    private void writeNew(Path file, InputStream content) throws IOException {
        Path made = PinnedDirectory.real(file);
        FileChannel channel = FileChannel.open(file, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                protection.fileAttributes());
        try {
            try (FileChannel open = channel; OutputStream out = Channels.newOutputStream(open)) {
                require(file);
                byte[] piece = new byte[COPY_BYTES];
                for (int count = content.read(piece); count >= 0; count = content.read(piece)) {
                    out.write(piece, 0, count);
                }
            }
        } catch (IOException failure) {
            deleteQuietly(made, failure);
            throw failure;
        }
    }

    /**
     * The file opened for writing, created owner-only if it is missing: the channel that holds a lock. A file that is there is the
     * account's own, else the lock could be held by anybody.
     */
    public FileChannel openLockFile(Path file) throws IOException {
        Path made = PinnedDirectory.real(file);
        try {
            FileChannel created = FileChannel.open(file, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                    protection.fileAttributes());
            try {
                require(file);
            } catch (IOException failure) {
                closeQuietly(created, failure);
                deleteQuietly(made, failure);
                throw failure;
            }
            return created;
        } catch (FileAlreadyExistsException existing) {
            OwnedPath.require(file);
            return FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        }
    }

    /**
     * Creates an empty owner-only file at this path if there is none, and answers whether this call created it. A file that is there
     * is the account's own.
     */
    public boolean createIfMissing(Path file) throws IOException {
        try {
            writeNew(file, new byte[0]);
            return true;
        } catch (FileAlreadyExistsException existing) {
            OwnedPath.require(file);
            return false;
        }
    }

    private void require(Path path) throws IOException {
        if (protection.settle(path, true).isPresent()) {
            throw new IOException("the state of the resident hook program could not be made private to its owner");
        }
    }

    /** Closes what a failure ends; a failure to close it is added to that failure and never takes its place. */
    static void closeQuietly(Closeable opened, Exception primary) {
        try {
            opened.close();
        } catch (IOException closeFailure) {
            primary.addSuppressed(closeFailure);
        }
    }

    /** Deletes what this call has made, by its real path from before it was made, so that no link put in its way later is followed. */
    private static void deleteQuietly(Path made, IOException primary) {
        try {
            PinnedDirectory.discard(made);
        } catch (IOException deleteFailure) {
            primary.addSuppressed(deleteFailure);
        }
    }
}
