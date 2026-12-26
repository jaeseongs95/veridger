// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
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
                for (Path child : children) {
                    remove(child);
                }
            }
        }
        Files.deleteIfExists(path);
    }
}
