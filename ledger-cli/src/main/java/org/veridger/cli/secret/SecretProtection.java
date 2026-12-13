// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.secret;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.files.FileProtection;
import org.veridger.files.ServicePrincipalAcl;

/**
 * Thin CLI adapter over {@link FileProtection} that selects POSIX or owner-plus-service ACL protection for newly created
 * secret directories and files and translates any {@link FileProtection.Exposure} into {@link FailureException}
 * ({@link ErrorCode#LOOSE_PERMISSIONS}), without duplicating OS or file-system branching.
 */
public final class SecretProtection {

    private final FileProtection delegate;

    SecretProtection(FileProtection delegate) {
        this.delegate = delegate;
    }

    FileProtection delegate() {
        return delegate;
    }

    /** The attributes a new directory is created with. */
    public FileAttribute<?>[] directoryAttributes() {
        return delegate.directoryAttributes();
    }

    /** The attributes a new file is created with. */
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
            throw new FailureException(ErrorCode.LOOSE_PERMISSIONS, path.toString(), describe(exposure));
        });
    }

    /** For a path this process has just created, before a byte of a secret is written: makes the protection certain. */
    public void settle(Path path) throws IOException {
        delegate.settle(path, true).ifPresent(exposure -> {
            throw new FailureException(ErrorCode.LOOSE_PERMISSIONS, path.toString(), describe(exposure));
        });
    }

    /**
     * Selects the protection of the file system of {@code directory}.
     *
     * @throws FailureException NON_POSIX_FILESYSTEM naming the directory when the file system has neither POSIX
     *         permissions nor ACLs
     */
    public static SecretProtection of(Path directory, ProcessUser processUser) throws IOException {
        FileProtection chosen = FileProtection.select(directory.getFileSystem(),
                fileSystem -> new FileProtection.Acl(processUser.current(fileSystem), ServicePrincipalAcl.principal(fileSystem),
                        false))
                .orElseThrow(() -> new FailureException(ErrorCode.NON_POSIX_FILESYSTEM, directory.toString()));
        return new SecretProtection(chosen);
    }

    private static String describe(FileProtection.Exposure exposure) {
        return switch (exposure) {
            case FileProtection.Exposure.EmptyAcl _ -> "an ACL without an entry";
            case FileProtection.Exposure.PosixMode(var mode) -> mode;
            case FileProtection.Exposure.AclPrincipal(var principal) -> "an ACL that allows " + principal;
        };
    }
}
