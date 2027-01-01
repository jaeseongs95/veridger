// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.jspecify.annotations.NullUnmarked;

/**
 * The ACL of a path on a file system with ACLs ({@link FileKind#ACL}): what an installer sets on the folders of a host, and what it
 * reads first so that a failed run can put it back. The view of the file system is taken here and nowhere else (rule ARC-033), and
 * it is the path itself that is read and changed, never what a symbolic link points at ({@link LinkOption#NOFOLLOW_LINKS}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AclAccess {

    /**
     * Replaces the whole ACL of {@code path} with {@code acl}, refusing symbolic links and reparse points. A folder whose ACL
     * was written takes nothing from the folders above: a later change of an ACL by any tool would hand their entries down to
     * it otherwise.
     */
    public static void set(Path path, List<AclEntry> acl) throws IOException {
        set(path, acl, true);
    }

    /**
     * As {@link #set(Path, List)}; with {@code keepOut} false, a folder goes on taking what the folders above give, as a folder
     * that the operator made somewhere else does.
     */
    public static void set(Path path, List<AclEntry> acl, boolean keepOut) throws IOException {
        BasicFileAttributes attributes = PathGuards.requireNotLink(path);
        write(requireView(path), path, attributes.isDirectory() && keepOut, acl);
    }

    /**
     * Whether the folder at {@code path} takes nothing from the folders above; false for a file.
     *
     * @throws IOException when {@code path} is a link/reparse point or the file system has no ACL view, or reading fails
     */
    public static boolean keepsOutInherited(Path path) throws IOException {
        BasicFileAttributes attributes = PathGuards.requireNotLink(path);
        requireView(path);
        return attributes.isDirectory() && PinnedDirectory.keepsOutInherited(path);
    }

    /**
     * The ACL of {@code path} (reading needs only the right to read the ACL).
     *
     * @throws IOException when {@code path} is a link/reparse point, the file system has no ACL view, or reading fails
     */
    public static List<AclEntry> read(Path path) throws IOException {
        PathGuards.requireNotLink(path);
        return requireView(path).getAcl();
    }

    /** Puts the ACL of {@code path} back as {@link #read} found it; a path whose ACL is as it was is not touched. */
    public static void restore(Path path, List<AclEntry> saved) throws IOException {
        restore(path, saved, true);
    }

    /** As {@link #restore(Path, List)} for a folder of which {@link #keepsOutInherited} said {@code keptOut} at that time. */
    public static void restore(Path path, List<AclEntry> saved, boolean keptOut) throws IOException {
        BasicFileAttributes attributes = PathGuards.requireNotLink(path);
        AclFileAttributeView view = requireView(path);
        boolean keepOut = attributes.isDirectory() && keptOut;
        if (!Objects.equals(saved, view.getAcl()) || !keepOut && keepsOutInherited(path)) {
            write(view, path, keepOut, saved);
        }
    }

    /** The owner of {@code path} (reading needs the right to read the ACL). */
    public static UserPrincipal owner(Path path) throws IOException {
        PathGuards.requireNotLink(path);
        return requireView(path).getOwner();
    }

    /**
     * Makes {@code owner} the owner of {@code path}. An elevated administrator can do this for a file whose ACL gives it
     * nothing: the Java runtime enables the restore privilege for the call.
     */
    public static void setOwner(Path path, UserPrincipal owner) throws IOException {
        PathGuards.requireNotLink(path);
        requireView(path).setOwner(owner);
    }

    private static void write(AclFileAttributeView view, Path path, boolean keepOut, List<AclEntry> acl) throws IOException {
        view.setAcl(acl);
        if (keepOut) {
            PinnedDirectory.keepOutInherited(path);
        }
    }

    private static AclFileAttributeView requireView(Path path) throws IOException {
        AclFileAttributeView view = findView(path);
        if (view == null) {
            throw new IOException("the ACL of the path cannot be accessed: the file system has no ACLs");
        }
        return view;
    }

    @NullUnmarked
    private static @Nullable AclFileAttributeView findView(Path path) {
        return Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    }
}
