// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.files.PinnedDirectory.NewFileMode;

/**
 * Who may use a file that {@link PinnedDirectory#writeAtomic(String, NewFile, PinnedDirectory.Content)} makes, and what it may
 * take the place of. All of it is settled on the file before it has its name.
 *
 * @param permissions the mode the file is created with, where the file system has POSIX permissions
 * @param exact       whether it is given the mode once more, because the umask or a change of its owner may have taken some of it
 * @param owner       the owner it is given, or {@code null} for the account of the process; only for POSIX permissions
 * @param group       the group it is given, or {@code null} for the one it is created with; only for POSIX permissions
 * @param protection  what makes it private before its first byte is written, or {@code null} when the mode alone does, or the ACL
 *                    it inherits
 * @param existing    what it may take the place of
 */
public record NewFile(String permissions, boolean exact, @Nullable UserPrincipal owner, @Nullable GroupPrincipal group,
        @Nullable Protection protection, Existing existing) {

    public NewFile {
        Objects.requireNonNull(permissions, "permissions");
        Objects.requireNonNull(existing, "existing");
    }

    /** What a new file may take the place of; a directory is always refused. */
    public enum Existing {
        /** Nothing, or a plain file. */
        PLAIN_FILE,
        /** Nothing, a plain file, or a link or a second name of a file: the entry is replaced, never what it leads to. */
        ANY_FILE,
        /** Nothing: a {@link java.nio.file.FileAlreadyExistsException} when something has the name. */
        NOTHING
    }

    /** The protection of a file with a secret in it. */
    public interface Protection {

        /** The attributes the file is created with, so that no other account can open it from its first moment. */
        FileAttribute<?>[] fileAttributes();

        /**
         * Makes the protection of the new, still empty file certain, or refuses it. On Windows the file is held open, so that no
         * other file can take its path meanwhile; elsewhere nothing may be changed here, and only looked at.
         */
        void settle(Path file) throws IOException;
    }

    /** A file with {@code mode} that replaces a plain file. */
    public static NewFile of(NewFileMode mode) {
        return new NewFile(mode.permissions(), mode.exact(), null, null, null, Existing.PLAIN_FILE);
    }

    /** A file with the owner, the group and the mode of {@code state}, that replaces a plain file. */
    public static NewFile like(PosixAccess.State state) {
        return new NewFile(PosixFilePermissions.toString(state.mode()), true, state.owner(), state.group(), null,
                Existing.PLAIN_FILE);
    }

    /**
     * A file in {@code directory} that only the account of this process can use, as {@link PrivateTemp#file} makes one: its mode
     * says so where the file system has POSIX permissions, and an ACL with that account alone where it has ACLs.
     */
    public static NewFile ownerOnly(Path directory) throws IOException {
        NewFile file = of(NewFileMode.PRIVATE);
        return FileKind.of(directory) == FileKind.ACL ? privateFile(file, directory, Set.of()) : file;
    }

    /**
     * As {@link #ownerOnly}, and where the file system has ACLs the accounts of the services of {@code roles} read the file too:
     * a secret that the installing user keeps for them.
     */
    public static NewFile ownerAndServices(Path directory, InstalledServices services, Set<ServiceRole> roles)
            throws IOException {
        NewFile file = of(NewFileMode.PRIVATE);
        if (FileKind.of(directory) != FileKind.ACL) {
            return file;
        }
        return privateFile(file, directory, services.principals(directory.getFileSystem(), roles));
    }

    private static NewFile privateFile(NewFile file, Path directory, Set<UserPrincipal> readers) throws IOException {
        FileSystem fileSystem = directory.getFileSystem();
        FileProtection acl = new FileProtection.Acl(ProcessAccount.principal(fileSystem), readers, false);
        return file.protectedBy(new Protection() {
            @Override
            public FileAttribute<?>[] fileAttributes() {
                return acl.fileAttributes();
            }

            @Override
            public void settle(Path created) throws IOException {
                if (acl.settle(created, true).isPresent()) {
                    throw new IOException("newly created file is exposed to another account");
                }
            }
        });
    }

    /** This file for {@code newOwner} and {@code newGroup}; {@code null} leaves the one it is created with. */
    public NewFile ownedBy(@Nullable UserPrincipal newOwner, @Nullable GroupPrincipal newGroup) {
        return new NewFile(permissions, true, newOwner, newGroup, protection, existing);
    }

    /** This file with {@code newProtection}. */
    public NewFile protectedBy(Protection newProtection) {
        return new NewFile(permissions, exact, owner, group, newProtection, existing);
    }

    /** This file in the place of what {@code replaced} allows. */
    public NewFile over(Existing replaced) {
        return new NewFile(permissions, exact, owner, group, protection, replaced);
    }
}
