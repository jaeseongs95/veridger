// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;

/**
 * A folder of the caller that it opens before it gives it to another account, so that it can give it its private mode again
 * whatever that account made of the mode meanwhile.
 *
 * <p>Where the file system lets an open folder be used by itself ({@link SecureDirectoryStream}) the mode is changed through
 * the handle: a folder that lets nobody in cannot be opened any more, and the path is not followed a second time. Elsewhere
 * nothing stays open, so that the folder can be written in and removed as any other, and {@link FileModes#apply} gives the mode.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class HeldFolder implements AutoCloseable {

    private final Path path;
    private final @Nullable SecureDirectoryStream<Path> held;

    /** Opens an existing plain folder; a link and anything but a folder is refused. */
    public static HeldFolder open(Path folder) throws IOException {
        BasicFileAttributes before = PathGuards.requirePlainDirectory(folder);
        DirectoryStream<Path> stream = Files.newDirectoryStream(folder);
        if (!(stream instanceof SecureDirectoryStream<Path> secure)) {
            stream.close();
            return new HeldFolder(folder, null);
        }
        boolean same = false;
        try {
            Object key = secure.getFileAttributeView(BasicFileAttributeView.class).readAttributes().fileKey();
            same = Objects.equals(before.fileKey(), key);
            if (!same) {
                throw new FileSystemException(folder.toString(), null, "the folder changed while it was opened");
            }
            return new HeldFolder(folder, secure);
        } finally {
            if (!same) {
                secure.close();
            }
        }
    }

    /** Gives the folder {@link FileModes#PRIVATE_DIRECTORY}; nothing where the file system has no POSIX permissions. */
    public void makePrivate() throws IOException {
        if (held == null) {
            FileModes.apply(path, FileModes.PRIVATE_DIRECTORY);
            return;
        }
        PosixFileAttributeView posix = findPosixView(held);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString(FileModes.PRIVATE_DIRECTORY));
        }
    }

    @Override
    public void close() throws IOException {
        if (held != null) {
            held.close();
        }
    }

    @NullUnmarked
    private static @Nullable PosixFileAttributeView findPosixView(SecureDirectoryStream<Path> folder) {
        return folder.getFileAttributeView(PosixFileAttributeView.class);
    }
}
