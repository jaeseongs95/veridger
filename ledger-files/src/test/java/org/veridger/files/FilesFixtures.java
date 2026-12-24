// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.testing.files.InMemoryFileSystem.Account;

/** What the tests of this module share: the accounts of an in-memory file system and the ACL entries the tests build. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class FilesFixtures {

    /** The file system the tests run on: one kind or the other, so a test of the host says which kind it needs. */
    static final FileSystem HOST = FileSystems.getDefault();
    static final Account OWNER = new Account("owner");
    static final Account OTHER = new Account("other");

    static AclEntry allow(UserPrincipal who, Set<AclEntryPermission> permissions) {
        return AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who).setPermissions(permissions).build();
    }

    static AclEntry deny(UserPrincipal who, AclEntryPermission permission) {
        return AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(who).setPermissions(permission).build();
    }

    static AclEntry fullControl(UserPrincipal who) {
        return allow(who, EnumSet.allOf(AclEntryPermission.class));
    }

    /** The kind of the volume of the temporary folder of the host, where the tests of the host make their files. */
    static FileKind hostKind() {
        try {
            return FileKind.of(Path.of(System.getProperty("java.io.tmpdir")));
        } catch (IOException unknown) {
            throw new UncheckedIOException(unknown);
        }
    }
}
