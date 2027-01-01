// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.PathGuards;

/** Removes a folder of an installation or an update with everything in it. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class FolderRemoval {

    /**
     * Deletes {@code path}, and before it what is in it when it is a folder. A symbolic link or a junction is deleted itself, never
     * what it leads to; one that has taken the place of a folder above {@code path} is refused, and nothing is deleted behind it.
     * Nothing happens when there is nothing at {@code path}.
     *
     * <p>Where the file system lets an open folder be used by itself ({@link SecureDirectoryStream}), what is in the folder is
     * removed relative to it and to the folders opened from it, so that an account that still writes somewhere below cannot lead
     * the removal elsewhere by renaming what it owns.
     */
    public static void remove(Path path) throws IOException {
        PathGuards.requireNoLinkAncestors(path);
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return;
        }
        if (attributes.isDirectory() && !PathGuards.isLinkOrReparse(attributes)) {
            try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
                if (children instanceof SecureDirectoryStream<Path> held) {
                    requireSameFolder(held, attributes, path);
                    empty(held);
                } else {
                    for (Path child : children) {
                        remove(child);
                    }
                }
            }
        }
        Files.deleteIfExists(path);
    }

    /** That the opened folder is the one that was looked at, not what took its name in between. */
    private static void requireSameFolder(SecureDirectoryStream<Path> opened, BasicFileAttributes expected, Path path)
            throws IOException {
        Object key = opened.getFileAttributeView(BasicFileAttributeView.class).readAttributes().fileKey();
        if (!Objects.equals(expected.fileKey(), key)) {
            throw new FileSystemException(path.toString(), null, "the folder changed while it was removed");
        }
    }

    /** Deletes what is in the open folder, by names relative to it; a link is deleted itself. */
    private static void empty(SecureDirectoryStream<Path> folder) throws IOException {
        for (Path child : folder) {
            Path name = Objects.requireNonNull(child.getFileName(), "a name in the folder");
            BasicFileAttributes attributes;
            try {
                attributes = folder.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                        .readAttributes();
            } catch (NoSuchFileException gone) {
                continue;
            }
            if (attributes.isDirectory() && !PathGuards.isLinkOrReparse(attributes)) {
                try (SecureDirectoryStream<Path> below = folder.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
                    empty(below);
                }
                folder.deleteDirectory(name);
            } else {
                folder.deleteFile(name);
            }
        }
    }
}
