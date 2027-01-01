// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.UserPrincipal;
import java.util.LinkedHashSet;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.ProcessUser;
import org.veridger.files.FileProtection;
import org.veridger.files.NewFile;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.ServiceRole;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.servertool.ServerErrorCode;

/**
 * Thin CLI adapter over {@link FileProtection} that selects POSIX or owner-plus-service ACL protection for newly created
 * secret directories and files and translates any {@link FileProtection.Exposure} into {@link FailureException}
 * ({@link ServerErrorCode#LOOSE_PERMISSIONS}), without duplicating OS or file-system branching.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class SecretProtection implements NewFile.Protection {

    @Getter(AccessLevel.PACKAGE)
    private final FileProtection delegate;

    /** The attributes a new directory is created with. */
    public FileAttribute<?>[] directoryAttributes() {
        return delegate.directoryAttributes();
    }

    /** The attributes a new file is created with. */
    @Override
    public FileAttribute<?>[] fileAttributes() {
        return delegate.fileAttributes();
    }

    /**
     * Refuses a newly created path that another principal can use.
     *
     * @throws FailureException LOOSE_PERMISSIONS naming the path and what is open
     */
    public void requireOwnerOnlyAccess(Path path) throws IOException {
        delegate.openExposure(path).ifPresent(exposure -> {
            throw new FailureException(ServerErrorCode.LOOSE_PERMISSIONS, path.toString(), exposure.describe());
        });
    }

    /** For a path this process has just created, before a byte of a secret is written: makes the protection certain. */
    @Override
    public void settle(Path path) throws IOException {
        delegate.settle(path, true).ifPresent(exposure -> {
            throw new FailureException(ServerErrorCode.LOOSE_PERMISSIONS, path.toString(), exposure.describe());
        });
    }

    /**
     * The protection of the folder of a use and of the secrets in it. On a file system with ACLs the readers are the accounts of
     * the services and SYSTEM: the host updater runs as SYSTEM and starts each program once with the secrets to make its AOT
     * cache.
     *
     * @throws FailureException NON_POSIX_FILESYSTEM naming the directory when the file system has neither POSIX
     *         permissions nor ACLs
     */
    public static SecretProtection of(Path directory, ProcessUser processUser, Set<ServiceRole> readers) throws IOException {
        return selected(directory, fileSystem -> {
            Set<UserPrincipal> read = new LinkedHashSet<>(processUser.services(fileSystem, readers));
            read.add(ServicePrincipalAcl.principal(fileSystem, WellKnownAccount.SYSTEM, WellKnownAccounts.host()));
            return new FileProtection.Acl(processUser.current(fileSystem), read, false);
        });
    }

    /**
     * As {@link #of}, for a directory above the folders of the uses, which the host updater is not given to read.
     *
     * @throws FailureException NON_POSIX_FILESYSTEM as {@link #of}
     */
    static SecretProtection above(Path directory, ProcessUser processUser, Set<ServiceRole> readers) throws IOException {
        return selected(directory, fileSystem -> new FileProtection.Acl(processUser.current(fileSystem),
                processUser.services(fileSystem, readers), false));
    }

    private static SecretProtection selected(Path directory, FileProtection.AclChoice acl) throws IOException {
        return new SecretProtection(FileProtection.select(directory, acl)
                .orElseThrow(() -> new FailureException(ServerErrorCode.NON_POSIX_FILESYSTEM, directory.toString())));
    }
}
