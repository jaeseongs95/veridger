// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.jspecify.annotations.NullUnmarked;

/**
 * Capability-selected file and directory creation protection ({@code posix}, {@code acl}, or unprotected) shared by
 * attachments, secrets, and hook session keys. Every inspection and newly created settlement uses
 * {@link LinkOption#NOFOLLOW_LINKS}.
 */
public sealed interface FileProtection
        permits FileProtection.Unprotected, FileProtection.Posix, FileProtection.Acl {

    /** Exposure found when inspecting a newly created path. */
    sealed interface Exposure permits Exposure.EmptyAcl, Exposure.PosixMode, Exposure.AclPrincipal {

        /** What is open, in the words of a failure message: the empty ACL, the mode, or the account the ACL allows. */
        default String describe() {
            return switch (this) {
                case EmptyAcl _ -> "an ACL without an entry";
                case PosixMode(var mode) -> mode;
                case AclPrincipal(var principal) -> "an ACL that allows " + principal;
            };
        }

        /** An ACL view reported an empty ACL (grants owner nothing or mirrors a NULL DACL). */
        record EmptyAcl() implements Exposure {
        }

        /** Group or other POSIX bits present on the inspected mode string. */
        record PosixMode(String mode) implements Exposure {
        }

        /** An ACL ALLOW entry grants more than harmless metadata access to another principal. */
        record AclPrincipal(String principalName) implements Exposure {
        }
    }

    /** What a caller makes of an ACL file system: its {@link Acl} (the owner and the readers differ by caller). */
    @FunctionalInterface
    interface AclChoice {

        Acl on(FileSystem fileSystem) throws IOException;
    }

    /**
     * The protection of the volume that holds {@code path}, chosen by what it supports ({@link FileKind}): {@link Posix} where it
     * has POSIX permissions, else the {@link Acl} that {@code acl} makes where it has ACLs (only then is it asked, because an
     * account is looked up for it), else nothing. The users of this module (the attachments, the secret store, the OAuth token
     * cache and the state folder of the hook client) take the choice from here and decide for themselves what a volume with neither
     * view means: the first ones refuse it, the hook client leaves the protection of the user profile ({@link Unprotected}).
     */
    static Optional<FileProtection> select(Path path, AclChoice acl) throws IOException {
        return switch (FileKind.of(path)) {
            case POSIX -> Optional.of(new Posix());
            case ACL -> Optional.of(acl.on(path.getFileSystem()));
            case OTHER -> Optional.empty();
        };
    }

    /** Attributes supplied when creating a private directory. */
    FileAttribute<?>[] directoryAttributes();

    /** Attributes supplied when creating a private regular file. */
    FileAttribute<?>[] fileAttributes();

    /**
     * Checks without following symbolic links whether another principal can access {@code path}. Returns empty when
     * owner-only (within policy) or when the file system supports neither POSIX nor ACL views.
     */
    Optional<Exposure> openExposure(Path path) throws IOException;

    /**
     * Settles newly created protection before sensitive bytes are written. On ACL file systems, optionally takes
     * ownership if {@code takeOwnershipIfNeeded} and replaces inherited permissive ACL entries with the policy ACL
     * using {@link LinkOption#NOFOLLOW_LINKS}, then returns any remaining exposure.
     */
    default Optional<Exposure> settle(Path path, boolean takeOwnershipIfNeeded) throws IOException {
        return openExposure(path);
    }

    /** No POSIX and no ACL view: relies on the default profile protection. */
    record Unprotected() implements FileProtection {

        @Override
        public FileAttribute<?>[] directoryAttributes() {
            return new FileAttribute<?>[0];
        }

        @Override
        public FileAttribute<?>[] fileAttributes() {
            return new FileAttribute<?>[0];
        }

        @Override
        public Optional<Exposure> openExposure(Path path) {
            return Optional.empty();
        }
    }

    /** POSIX permissions ({@code rwx------} directories, {@code rw-------} files). */
    record Posix() implements FileProtection {

        public static final Set<PosixFilePermission> DIRECTORY_MODE =
                Set.copyOf(PosixFilePermissions.fromString("rwx------"));
        public static final Set<PosixFilePermission> FILE_MODE =
                Set.copyOf(PosixFilePermissions.fromString("rw-------"));
        public static final Set<PosixFilePermission> GROUP_AND_OTHERS = Set.of(
                PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE,
                PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE);

        @Override
        public FileAttribute<?>[] directoryAttributes() {
            return new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(DIRECTORY_MODE)};
        }

        @Override
        public FileAttribute<?>[] fileAttributes() {
            return new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(FILE_MODE)};
        }

        @Override
        public Optional<Exposure> openExposure(Path path) throws IOException {
            PosixFileAttributes attributes = Files.readAttributes(path, PosixFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink() || attributes.isOther()) {
                throw new FileSystemException(path.toString(), null, "symbolic link or reparse point");
            }
            Set<PosixFilePermission> mode = attributes.permissions();
            if (!Collections.disjoint(mode, GROUP_AND_OTHERS)) {
                return Optional.of(new Exposure.PosixMode(PosixFilePermissions.toString(mode)));
            }
            return Optional.empty();
        }
    }

    /** What a protection lets a principal have on an ACL; the rights of no entry may go beyond it. */
    @FunctionalInterface
    interface Allowance {
        Set<AclEntryPermission> of(UserPrincipal principal) throws IOException;
    }

    /**
     * The one judgment of an ACL: an empty ACL is exposed, and so is an ACL with an entry that allows its principal more than
     * {@code allowed} gives that principal; an entry that allows only the harmless rights ({@link ServicePrincipalAcl#HARMLESS})
     * exposes nothing. The first such entry is named.
     */
    static Optional<Exposure> exposureOf(List<AclEntry> acl, Allowance allowed) throws IOException {
        if (acl.isEmpty()) {
            return Optional.of(new Exposure.EmptyAcl());
        }
        for (AclEntry entry : acl) {
            if (entry.type() == AclEntryType.ALLOW && !ServicePrincipalAcl.HARMLESS.containsAll(entry.permissions())
                    && !allowed.of(entry.principal()).containsAll(entry.permissions())) {
                return Optional.of(new Exposure.AclPrincipal(entry.principal().getName()));
            }
        }
        return Optional.empty();
    }

    /** {@code acl:acl} file creation attribute. */
    record AclAttribute(List<AclEntry> value) implements FileAttribute<List<AclEntry>> {

        private static final String NAME = "acl:acl";

        @Override
        public String name() {
            return NAME;
        }
    }

    /**
     * ACL protection granting {@code owner} full control, optionally allowing {@code readers} (the accounts of the services) to
     * read: a folder with {@link ServicePrincipalAcl#READ_FOLDER}, a file with {@link ServicePrincipalAcl#READ_FILE}, the sets that
     * {@link #entries} gives them. With {@code allowAdministrativeReads} the built-in administrative principals
     * ({@link ServicePrincipalAcl#isAdministrative}) that an inherited ACL names are left as they are, whatever rights they hold:
     * they can take the ownership of any file, so no ACL keeps them out, and taking their entries away protects nothing.
     */
    record Acl(UserPrincipal owner, Set<UserPrincipal> readers, boolean allowAdministrativeReads)
            implements FileProtection {

        public Acl {
            readers = Collections.unmodifiableSet(new LinkedHashSet<>(readers));
        }

        public Acl(UserPrincipal owner) {
            this(owner, Set.of(), false);
        }

        public List<AclEntry> entries(boolean directory) {
            return readers.isEmpty()
                    ? ServicePrincipalAcl.ownerOnly(owner, directory)
                    : ServicePrincipalAcl.ownerAndServices(owner, readers, directory);
        }

        @Override
        public FileAttribute<?>[] directoryAttributes() {
            return new FileAttribute<?>[] {new AclAttribute(entries(true))};
        }

        @Override
        public FileAttribute<?>[] fileAttributes() {
            return new FileAttribute<?>[] {new AclAttribute(entries(false))};
        }

        @Override
        public Optional<Exposure> openExposure(Path path) throws IOException {
            boolean directory = PathGuards.requireNotLink(path).isDirectory();
            AclFileAttributeView view = findAclView(path);
            if (view == null) {
                throw new IOException("the ACL of the path cannot be read: the file system has no ACLs");
            }
            return exposureOf(view.getAcl(), principal -> allowance(principal, directory));
        }

        /**
         * What this protection lets {@code principal} have: all to the owner, the read of a folder or of a file to a reader (as
         * {@link #entries} grants it), all to the administrators when they are left as they are.
         */
        private Set<AclEntryPermission> allowance(UserPrincipal principal, boolean directory) throws IOException {
            if (Objects.equals(principal, owner)
                    || allowAdministrativeReads && ServicePrincipalAcl.isAdministrative(principal)) {
                return EnumSet.allOf(AclEntryPermission.class);
            }
            if (!readers.contains(principal)) {
                return Set.of();
            }
            return directory ? ServicePrincipalAcl.READ_FOLDER : ServicePrincipalAcl.READ_FILE;
        }

        @Override
        public Optional<Exposure> settle(Path path, boolean takeOwnershipIfNeeded) throws IOException {
            BasicFileAttributes attributes = PathGuards.requireNotLink(path);
            FileOwnerAttributeView ownerView = findOwnerView(path);
            if (takeOwnershipIfNeeded && ownerView != null && !Objects.equals(ownerView.getOwner(), owner)) {
                ownerView.setOwner(owner);
            }
            if (openExposure(path).isPresent()) {
                AclFileAttributeView view = findAclView(path);
                if (view == null) {
                    throw new IOException("the ACL of the path cannot be changed: the file system has no ACLs");
                }
                view.setAcl(entries(attributes.isDirectory()));
            }
            return openExposure(path);
        }

        @NullUnmarked
        private static @Nullable AclFileAttributeView findAclView(Path path) {
            return Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        }

        @NullUnmarked
        private static @Nullable FileOwnerAttributeView findOwnerView(Path path) {
            return Files.getFileAttributeView(path, FileOwnerAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        }
    }
}
