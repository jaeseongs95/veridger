// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.jspecify.annotations.NullUnmarked;

/**
 * The owner, the group and the mode of a path on a file system with POSIX permissions ({@link FileKind#POSIX}): what an installer
 * gives to the folders of a host, and what it reads first so that a failed run can put it back. The view of the file system is
 * taken here and nowhere else (rule ARC-033). Every read and change is of the path itself and refuses a symbolic link
 * ({@link LinkOption#NOFOLLOW_LINKS}), so that a link never leads a change to what it points at.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PosixAccess {

    /** The owner, the group and the mode of a path, as {@link #read} found them. */
    public record State(UserPrincipal owner, GroupPrincipal group, Set<PosixFilePermission> mode) {

        /** The mode as {@link NewFile} and {@link FileModes} take it, such as {@code rw-r--r--}. */
        public String modeText() {
            return PosixFilePermissions.toString(mode);
        }
    }

    /**
     * Gives {@code path} {@code mode} and, when they are given, the owner and the group, as {@code install -m -o -g} did.
     *
     * @throws FileSystemException when {@code path} is a symbolic link
     * @throws IOException when the file system has no POSIX permissions
     */
    public static void give(Path path, String mode, @Nullable UserPrincipal owner, @Nullable GroupPrincipal group) throws IOException {
        PosixFileAttributeView view = requireView(path);
        PosixFileAttributes attributes = view.readAttributes();
        if (attributes.isSymbolicLink() || attributes.isOther()) {
            throw new FileSystemException(path.toString(), null, "symbolic link or reparse point");
        }
        if (owner != null) {
            view.setOwner(owner);
        }
        if (group != null) {
            view.setGroup(group);
        }
        FileModes.apply(path, mode);
    }

    /**
     * The owner, the group and the mode of {@code path}; nothing is changed by reading.
     *
     * @throws FileSystemException when {@code path} is a symbolic link or non-regular special file
     */
    public static State read(Path path) throws IOException {
        PosixFileAttributes attributes = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink() || attributes.isOther()) {
            throw new FileSystemException(path.toString(), null, "symbolic link or reparse point");
        }
        return new State(attributes.owner(), attributes.group(), attributes.permissions());
    }

    /**
     * Puts the owner, the group and the mode of {@code path} back as {@link #read} found them; what is as it was is not touched.
     *
     * @throws FileSystemException when {@code path} is now a symbolic link
     * @throws IOException when the file system has no POSIX permissions
     */
    public static void restore(Path path, State saved) throws IOException {
        PosixFileAttributeView view = requireView(path);
        PosixFileAttributes now = view.readAttributes();
        if (now.isSymbolicLink() || now.isOther()) {
            throw new FileSystemException(path.toString(), null, "symbolic link or reparse point");
        }
        if (!Objects.equals(now.owner(), saved.owner())) {
            view.setOwner(saved.owner());
        }
        if (!Objects.equals(now.group(), saved.group())) {
            view.setGroup(saved.group());
        }
        FileModes.apply(path, saved.mode());
    }

    /** The POSIX view of {@code path} itself, or an {@code IOException} where the file system has none (as {@link AclAccess}). */
    private static PosixFileAttributeView requireView(Path path) throws IOException {
        PosixFileAttributeView view = findView(path);
        if (view == null) {
            throw new IOException("the owner, group and mode of the path cannot be accessed: the file system has no POSIX permissions");
        }
        return view;
    }

    @NullUnmarked
    private static @Nullable PosixFileAttributeView findView(Path path) {
        return Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    }
}
