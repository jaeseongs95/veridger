// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;

/**
 * Package-private {@link LinkOption#NOFOLLOW_LINKS} checks shared across this module so symbolic links and reparse
 * points (including Windows directory junctions, reported with {@link BasicFileAttributes#isOther()}) are refused
 * uniformly before reading or modifying permissions or ACLs.
 */
final class PathGuards {

    private PathGuards() {
    }

    /** Reads attributes without following links and refuses symbolic links or reparse points. */
    static BasicFileAttributes requireNotLink(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink() || attributes.isOther()) {
            throw new FileSystemException(path.toString(), null, "symbolic link or reparse point");
        }
        return attributes;
    }

    /** Reads attributes if {@code path} exists without following links, refusing symbolic links or reparse points. */
    static Optional<BasicFileAttributes> readPlainIfPresent(Path path) throws IOException {
        try {
            return Optional.of(requireNotLink(path));
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        }
    }

    /** Requires {@code path} to be an existing plain directory (never a symbolic link, reparse point, or regular file). */
    static BasicFileAttributes requirePlainDirectory(Path path) throws IOException {
        BasicFileAttributes attributes = requireNotLink(path);
        if (!attributes.isDirectory()) {
            throw new FileSystemException(path.toString(), null, "not a directory");
        }
        return attributes;
    }
}
