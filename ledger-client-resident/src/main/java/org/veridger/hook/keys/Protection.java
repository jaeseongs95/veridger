// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import org.jspecify.annotations.Nullable;
import org.veridger.files.FileProtection;
import org.veridger.hook.keys.HostKeyException.Reason;

/**
 * Thin module adapter over {@link FileProtection} that maps any {@link FileProtection.Exposure} on a newly created key
 * directory or key file to {@link HostKeyException} ({@link Reason#TOO_OPEN}), with no redundant OS or file-system branching.
 */
record Protection(FileProtection delegate) {

    /** The attributes that a folder is created with. */
    FileAttribute<?>[] folderAttributes() {
        return delegate.directoryAttributes();
    }

    /** The attributes that a key file is created with. */
    FileAttribute<?>[] fileAttributes() {
        return delegate.fileAttributes();
    }

    /** Refuses a newly created path that another principal can use; changes nothing. */
    void requireOwnerOnly(Path path) throws IOException {
        delegate.openExposure(path).ifPresent(_ -> {
            throw new HostKeyException(Reason.TOO_OPEN, null);
        });
    }

    /** Settles newly created protection before key bytes are written, refusing any remaining exposure. */
    void settle(Path path) throws IOException {
        delegate.settle(path, true).ifPresent(_ -> {
            throw new HostKeyException(Reason.TOO_OPEN, null);
        });
    }

    /**
     * Selects, via {@link FileProtection#select}, the protection for {@code userName} of what is kept in {@code folder}: chosen by
     * the volume that holds the folder (or would hold it).
     *
     * @throws HostKeyException with {@link Reason#OWNER_UNKNOWN} where the volume uses ACLs and no account name was given
     * @throws IOException if the account is not known to the file system, or the volume cannot be found or read
     */
    static Protection of(Path folder, @Nullable String userName) throws IOException {
        FileProtection chosen = FileProtection.select(folder, aclSystem -> {
            if (userName == null || userName.isBlank()) {
                throw new HostKeyException(Reason.OWNER_UNKNOWN, null);
            }
            return new FileProtection.Acl(aclSystem.getUserPrincipalLookupService().lookupPrincipalByName(userName));
        }).orElseGet(FileProtection.Unprotected::new);
        return new Protection(chosen);
    }
}
