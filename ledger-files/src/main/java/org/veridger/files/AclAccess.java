// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.List;
import java.util.Objects;

/**
 * The ACL of a path on a file system with ACLs ({@link FileKind#ACL}): what an installer sets on the folders of a host, and what it
 * reads first so that a failed run can put it back. The view of the file system is taken here and nowhere else (rule ARC-033), and
 * it is the path itself that is read and changed, never what a symbolic link points at ({@link LinkOption#NOFOLLOW_LINKS}). The
 * owner is never changed.
 */
public final class AclAccess {

    private AclAccess() {
    }

    /** Replaces the whole ACL of {@code path} with {@code acl}. */
    public static void set(Path path, List<AclEntry> acl) throws IOException {
        view(path).setAcl(acl);
    }

    /**
     * The ACL of {@code path} (reading needs only the right to read the ACL).
     *
     * @throws IOException when the file system of {@code path} has no ACL view, or the ACL cannot be read
     */
    public static List<AclEntry> read(Path path) throws IOException {
        AclFileAttributeView view = view(path);
        if (view == null) {
            throw new IOException("the ACL of the path cannot be read: the file system has no ACLs");
        }
        return view.getAcl();
    }

    /** Puts the ACL of {@code path} back as {@link #read} found it; a path whose ACL is as it was is not touched. */
    public static void restore(Path path, List<AclEntry> saved) throws IOException {
        AclFileAttributeView view = view(path);
        if (!Objects.equals(saved, view.getAcl())) {
            view.setAcl(saved);
        }
    }

    private static AclFileAttributeView view(Path path) {
        return Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    }
}
