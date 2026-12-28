// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.ServiceAccountProperties;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.files.FileProtection;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.springframework.stereotype.Component;

/**
 * The one place that makes what only the service account may use, and reads it: the attachment directory, its sub folders and
 * files, the key directory and the key files. <b>Creation is owner-only</b>, chosen by what the file system supports and never by the
 * name of the operating system: POSIX permissions {@code rwx------} (directory) and {@code rw-------} (file), or on a file system
 * with ACLs an ACL with the entry of the account of this process (everything) and the entry of the account that the services run
 * as ({@link ServiceAccountProperties}, read; the key files that the installing user made are read by the services,
 * {@link ServicePrincipalAcl}); a file system with neither view cannot hold a private file and is refused for a creation.
 *
 * <p><b>Reading and using what exists does not look at who may reach it.</b> The personal edition trusts the whole PC: broad
 * permissions (group and other bits, an ACL entry for Users or Authenticated Users, which a folder on a data volume or under the
 * root of the system drive inherits by default on Windows), an owner that is not the account of this process and a link are all
 * accepted, because a refusal at the start would block a personal user who did nothing wrong. Only what is not of the expected
 * kind is refused, with ARTIFACT_STORAGE_UNSAFE: a path that is not a regular file where a file belongs, or not a directory where a
 * folder belongs (a link is followed to what it points at). The checks of the owner and of the permissions that this class once
 * made at every read were removed with the rule; there is no setting to bring them back.
 *
 * <p><b>What the server makes inside the storage is never reached through a link.</b> The links that are followed are those of
 * the paths the owner sets: the storage folder, the key folder and a key file ({@link #openKeyFile}). A stored file and the folder
 * of the storage that holds it are made by this server and are never a link where nothing went wrong, so a stored file is opened
 * with {@link LinkOption#NOFOLLOW_LINKS} (the open itself refuses a link, so it cannot be swapped for one between a check and the
 * open) inside a folder that has to be a real folder (not a link, not a junction or other reparse point), checked before anything
 * is made or opened there.
 *
 * <p><b>A followed link does not bring the keys into the storage.</b> That the keys are kept outside the storage folder holds for
 * the places that the paths of the owner lead to ({@link #requireOutside}), not only for how the paths are written.
 *
 * <p>Delegates POSIX/ACL protection and {@code NOFOLLOW_LINKS} settlement to the shared {@code ledger-files} module
 * ({@link FileProtection}).
 */
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor
public class PrivateFiles {

    private final ServiceAccountProperties service;

    /**
     * The attributes a new directory or file is created with, so that it is private from its first moment.
     *
     * @param near      a path on the file system that the new one is made on
     * @param directory true for a directory
     */
    public FileAttribute<?>[] attributesFor(Path near, boolean directory) {
        FileProtection protection = protection(near);
        return directory ? protection.directoryAttributes() : protection.fileAttributes();
    }

    /** The detail of the refusal of a stored file that is a link: the open, which does not follow links, met one. */
    public static final String LINK_IN_STORAGE = ErrorPhrase.LINK_IN_STORAGE.text();

    /** The detail of the refusal of a folder of the storage that is not a real folder (a link, a junction or nothing). */
    public static final String FOLDER_NOT_OWN = ErrorPhrase.FOLDER_NOT_OWN.text();

    /**
     * Opens the stored file for reading and writing and creates it, private from its first moment, when it is missing (the creation
     * is one atomic step of the file system, so of two first requests one creates it and the other opens it). Its folder has to be a
     * real folder and the file is never reached through a link; a path that is not a regular file is closed and refused. The caller
     * closes the channel.
     */
    public FileChannel openReadWrite(Path file) throws IOException {
        requireOwnFolder(file);
        try {
            return createOwn(file);
        } catch (FileAlreadyExistsException existing) {
            return openOwn(file, StandardOpenOption.READ, StandardOpenOption.WRITE);
        }
    }

    /**
     * Creates the stored file and opens it. One whose protection could not be made certain is deleted again: the next request would
     * take it for a file that was there, and write to it as it is.
     */
    private FileChannel createOwn(Path file) throws IOException {
        Path made = PinnedDirectory.real(file);
        // a creation never follows a link: a link already at the path makes it fail as an existing file
        FileChannel channel = FileChannel.open(file,
                Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE),
                attributesFor(file, false));
        try (Checked created = new Checked(channel, made)) {
            settle(file);
            requireOwnFile(file);
            return created.pass();
        }
    }

    /**
     * Opens a stored file that has to exist for reading and writing and never creates it: a file that is gone (its upload was
     * removed) is a {@link java.nio.file.NoSuchFileException}, not a new empty file without a row. Its folder has to be a real folder
     * and the file is never reached through a link; a path that is not a regular file is closed and refused. The caller closes the
     * channel.
     */
    public FileChannel openExistingReadWrite(Path file) throws IOException {
        requireOwnFolder(file);
        return openOwn(file, StandardOpenOption.READ, StandardOpenOption.WRITE);
    }

    /**
     * Opens an existing stored file for reading. Its folder has to be a real folder and the file is never reached through a link;
     * nothing there, or not a regular file, is refused. The caller closes the channel.
     */
    public FileChannel openRead(Path file) throws IOException {
        requireOwnFolder(file);
        // the defined answer for nothing there or a directory (opening a directory fails differently on each system); the open that
        // follows does not follow a link either, so a link put there after this check is refused as well
        try {
            requireOwnFile(file);
        } catch (NoSuchFileException missing) {
            throw unsafe(ErrorPhrase.FILE_MISSING.text(), missing);
        }
        return openOwn(file, StandardOpenOption.READ);
    }

    /** Opens a stored file that exists and requires what was opened to be a regular file. */
    private static FileChannel openOwn(Path file, OpenOption... options) throws IOException {
        try (Checked opened = new Checked(openStored(file, options), null)) {
            requireOwnFile(file);
            return opened.pass();
        }
    }

    /**
     * An open channel that is still being checked: closed unless it passed, whatever stopped the check, and a failure to close it is
     * kept as a suppressed exception of that. A file that was created for it is deleted as well.
     */
    @RequiredArgsConstructor
    private static final class Checked implements AutoCloseable {

        private final FileChannel channel;
        private final @Nullable Path created;
        private boolean passed;

        FileChannel pass() {
            passed = true;
            return channel;
        }

        @Override
        public void close() throws IOException {
            if (passed) {
                return;
            }
            try (channel) {
                if (created != null) {
                    PinnedDirectory.discard(created);
                }
            }
        }
    }

    /** Opens an existing key file for reading; the key file and its folder are set by the owner, so a link is followed. */
    public FileChannel openKeyFile(Path file) throws IOException {
        requireFile(file);
        return FileChannel.open(file, StandardOpenOption.READ);
    }

    /** Creates a new empty private stored file (it must not exist) in a folder that has to be a real folder. */
    public void createFile(Path file) throws IOException {
        requireOwnFolder(file);
        createOwn(file).close();
    }

    /**
     * Writes a new private key file, whose name must be free; the key folder is set by the owner and may be a link. One handle
     * makes the file, is held while its protection is made certain, writes the key and gives the file its name: the key never goes
     * into a file that another account put at the path, and a file that could not be written in full is not left behind.
     */
    public void writeNewKeyFile(Path file, byte[] key) throws IOException {
        Path folder = file.toAbsolutePath().getParent().toRealPath();
        NewFile privateFile = NewFile.of(NewFileMode.PRIVATE).over(NewFile.Existing.NOTHING)
                .protectedBy(new NewFile.Protection() {
                    @Override
                    public FileAttribute<?>[] fileAttributes() {
                        return attributesFor(folder, false);
                    }

                    @Override
                    public void settle(Path created) throws IOException {
                        PrivateFiles.this.settle(created);
                    }
                });
        try (PinnedDirectory pinned = PinnedDirectory.open(folder)) {
            pinned.writeAtomic(file.getFileName().toString(), privateFile, out -> out.write(key));
        }
    }

    /**
     * Opens a stored file with {@link LinkOption#NOFOLLOW_LINKS}; a refusal because a link stands there is ARTIFACT_STORAGE_UNSAFE
     * ({@link #LINK_IN_STORAGE}), the other failures are given as they are.
     */
    private static FileChannel openStored(Path file, OpenOption... options) throws IOException {
        Set<OpenOption> noFollow = new HashSet<>(List.of(options));
        noFollow.add(LinkOption.NOFOLLOW_LINKS);
        try {
            return FileChannel.open(file, noFollow);
        } catch (NoSuchFileException | FileAlreadyExistsException defined) {
            throw defined;
        } catch (IOException refused) {
            // the JDK reports the refused link as a FileSystemException on Windows and as a plain IOException (ELOOP) on Linux
            if (isLink(file, refused)) {
                throw unsafe(LINK_IN_STORAGE, refused);
            }
            throw refused;
        }
    }

    /**
     * Whether a link or another reparse point stands at {@code file}, whose open was {@code refused}. When that cannot be read, the
     * open stays the failure that is told, with this one as suppressed.
     */
    private static boolean isLink(Path file, IOException refused) {
        try {
            return attributesIfPresent(file, LinkOption.NOFOLLOW_LINKS).filter(PathGuards::isLinkOrReparse).isPresent();
        } catch (IOException unreadable) {
            refused.addSuppressed(unreadable);
            return false;
        }
    }

    /**
     * The attributes of what stands at {@code path}, empty only when it is known that nothing is there: the path or a folder above it
     * is missing, or a file stands where a folder above it belongs (which some systems report as another failure than a missing path).
     * Every other failure is thrown: a path that cannot be read is not a free one, as {@link Files#exists} would have it.
     */
    static Optional<BasicFileAttributes> attributesIfPresent(Path path, LinkOption... options) throws IOException {
        try {
            return Optional.of(Files.readAttributes(path, BasicFileAttributes.class, options));
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        } catch (IOException unreadable) {
            Path folder = path.toAbsolutePath().getParent();
            if (folder == null || attributesIfPresent(folder).filter(BasicFileAttributes::isDirectory).isPresent()) {
                throw unreadable;
            }
            return Optional.empty();
        }
    }

    /** Whether something stands at {@code path} ({@link #attributesIfPresent}). */
    static boolean isPresent(Path path, LinkOption... options) throws IOException {
        return attributesIfPresent(path, options).isPresent();
    }

    /**
     * Requires the folder that holds the stored file to be a real folder: not a link, not a junction or another reparse point (the
     * attributes are read without following, and {@link BasicFileAttributes#isOther()} is true for a reparse point that is not a
     * symbolic link). A folder that is not there is a {@link NoSuchFileException}, as for a file that is gone.
     */
    static void requireOwnFolder(Path file) throws IOException {
        requireOwnDirectory(file.toAbsolutePath().getParent());
    }

    /**
     * Requires {@code folder} to be a real folder of the storage ({@link #requireOwnFolder}): a Windows junction reads as a
     * folder and as a reparse point at once, so a check that asks only whether it is a folder would pass it.
     */
    static void requireOwnDirectory(Path folder) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NotDirectoryException standsInTheWay) {
            throw unsafe(FOLDER_NOT_OWN, standsInTheWay);
        }
        if (!isOwnDirectory(attributes)) {
            throw unsafe(FOLDER_NOT_OWN);
        }
    }

    /** Whether these attributes, read without following a link, are those of a real folder: not a link, a junction or a file. */
    static boolean isOwnDirectory(BasicFileAttributes attributes) {
        return attributes.isDirectory() && !PathGuards.isLinkOrReparse(attributes);
    }

    /** Requires the stored file to be a regular file, read without following a link. */
    private static void requireOwnFile(Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            throw unsafe(ErrorPhrase.FILE_EXPECTED_NOT_LINK.text());
        }
    }

    /** Settles a folder that was just made; one that stays exposed is deleted again, so no later request uses it as it is. */
    private void settleNew(Path directory) throws IOException {
        Path made = PinnedDirectory.real(directory);
        try {
            settle(directory);
        } catch (IOException | InfrastructureException failure) {
            try {
                PinnedDirectory.discard(made);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /**
     * Creates the directory, private from its first moment, when it is missing, and requires it to be a directory. A missing
     * parent (and its missing ancestors) is made first with the default attributes of the file system: the product makes its own
     * folders, for example the {@code data} folder of a fresh home, and such a folder holds no secret (only the directory of the
     * attachments or of the keys and what is below it is owner-only). An existing folder is used as it is: who else may reach it
     * is not looked at.
     */
    public void ensureDirectory(Path directory) {
        try {
            if (!isPresent(directory)) {
                Path parent = directory.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                try {
                    Files.createDirectory(directory, attributesFor(directory, true));
                    settleNew(directory);
                } catch (FileAlreadyExistsException madeByAnother) {
                    // another request made it between the check and the creation: it is used when it is a folder
                    requireDirectory(directory);
                }
            }
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
        requireDirectory(directory);
    }

    /** Requires an existing directory (a link is followed to the directory it points at). Who may reach it is not looked at. */
    public void requireDirectory(Path directory) {
        requireKind(directory, true);
    }

    /** The detail of the refusal of a key folder or a key file that is inside the storage. */
    public static final String KEYS_IN_STORAGE = ErrorPhrase.KEYS_IN_STORAGE.text();

    /**
     * Requires {@code keys}, a key folder or a key file, to be outside {@code storage} once the links of both paths are followed
     * ({@link #followed}). Neither has to be there yet: a folder that is made later is made where its path leads now.
     */
    public void requireOutside(Path keys, Path storage) {
        try {
            if (leadsInto(keys, storage)) {
                throw unsafe(KEYS_IN_STORAGE);
            }
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
    }

    /**
     * Whether {@code path} is in {@code folder} or is it, once the links of both are followed ({@link #followed}).
     *
     * @throws IOException when this cannot be told: a part of a path cannot be looked at, or is a link that leads nowhere
     */
    public static boolean leadsInto(Path path, Path folder) throws IOException {
        return followed(path).startsWith(followed(folder));
    }

    /**
     * Where {@code path} leads once its links are followed. What is not there yet is taken below the real path of the nearest folder
     * that is, because it would be made there: a link above a missing folder counts like one above a folder that exists.
     *
     * @throws IOException when a part of the path cannot be looked at, or is a link that leads nowhere
     */
    static Path followed(Path path) throws IOException {
        Path there = path.toAbsolutePath().normalize();
        Path missing = there.getFileSystem().getPath("");
        while (!isPresent(there, LinkOption.NOFOLLOW_LINKS)) {
            Path parent = there.getParent();
            if (parent == null) {
                return there.resolve(missing);
            }
            missing = there.getFileName().resolve(missing);
            there = parent;
        }
        return there.toRealPath().resolve(missing).normalize();
    }

    /** Requires an existing regular file (a link is followed to the file it points at). Who may reach it is not looked at. */
    public void requireFile(Path file) {
        requireKind(file, false);
    }

    private void requireKind(Path path, boolean directory) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            if (directory ? !attributes.isDirectory() : !attributes.isRegularFile()) {
                throw unsafe(directory ? ErrorPhrase.DIRECTORY_EXPECTED_NOT_FILE.text()
                        : ErrorPhrase.FILE_EXPECTED_NOT_DIRECTORY.text());
            }
        } catch (NoSuchFileException | NotDirectoryException missing) {
            // nothing is there, or a file stands in the way of the path: a defined answer, not a failure of the disk
            throw unsafe(directory ? ErrorPhrase.DIRECTORY_MISSING.text() : ErrorPhrase.FILE_MISSING.text(),
                    missing);
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
    }

    /** The protection of what is kept at {@code path}, chosen by the volume that holds it. */
    private FileProtection protection(Path path) {
        try {
            return FileProtection
                    .select(path, aclSystem -> new FileProtection.Acl(processUser(aclSystem),
                            serviceAccount(aclSystem), true))
                    .orElseThrow(() -> unsafe(ErrorPhrase.NO_FILE_PROTECTION.text()));
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
    }

    /**
     * Settles newly created protection (POSIX verification or inherited ACL replacement) using
     * {@link LinkOption#NOFOLLOW_LINKS} before bytes are written, refusing any remaining exposure.
     */
    private void settle(Path path) throws IOException {
        FileProtection protection = protection(path);
        protection.settle(path, true).ifPresent(exposure -> {
            throw unsafe(ErrorPhrase.NEW_PATH_EXPOSED.text(exposure.describe()));
        });
    }

    /** The service account as a principal of the file system. */
    private UserPrincipal serviceAccount(FileSystem fileSystem) {
        try {
            return ServicePrincipalAcl.principal(fileSystem, service.account());
        } catch (UserPrincipalNotFoundException unknown) {
            throw unsafe(ErrorPhrase.SERVICE_ACCOUNT_UNKNOWN.text(), unknown);
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
    }

    /** The account of this process (JDK ProcessHandle) as a principal of the file system, so that it compares equal to a file owner. */
    private static UserPrincipal processUser(FileSystem fileSystem) {
        try {
            return ProcessAccount.principal(fileSystem);
        } catch (UserPrincipalNotFoundException unknown) {
            // the account of the process is not known to the file system: an owner-only file cannot be made for it (not a disk failure)
            throw unsafe(ErrorPhrase.PROCESS_ACCOUNT_UNKNOWN.text(), unknown);
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
    }

    private static InfrastructureException unsafe(String what) {
        return new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE, List.of(what));
    }

    private static InfrastructureException unsafe(String what, Throwable cause) {
        return new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE, List.of(what), cause);
    }
}
