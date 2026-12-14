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
 * Shared {@link LinkOption#NOFOLLOW_LINKS} checks so symbolic links and reparse points (including Windows directory
 * junctions, reported with {@link BasicFileAttributes#isOther()}) are refused uniformly before reading, writing, or
 * modifying permissions or ACLs.
 */
public final class PathGuards {

    private PathGuards() {
    }

    /** Reads attributes without following links and refuses symbolic links or reparse points. */
    public static BasicFileAttributes requireNotLink(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink() || attributes.isOther()) {
            throw new FileSystemException(path.toString(), null, "symbolic link or reparse point");
        }
        return attributes;
    }

    /** Reads attributes if {@code path} exists without following links, refusing symbolic links or reparse points. */
    public static Optional<BasicFileAttributes> readPlainIfPresent(Path path) throws IOException {
        try {
            return Optional.of(requireNotLink(path));
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        }
    }

    /** Requires {@code path} to be an existing plain directory (never a symbolic link, reparse point, or regular file). */
    public static BasicFileAttributes requirePlainDirectory(Path path) throws IOException {
        BasicFileAttributes attributes = requireNotLink(path);
        if (!attributes.isDirectory()) {
            throw new FileSystemException(path.toString(), null, "not a directory");
        }
        return attributes;
    }

    /** Verifies every existing ancestor directory of {@code path} (from root downward) is a plain directory, not a link. */
    public static void requireNoLinkAncestors(Path path) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null) {
            return;
        }
        Path root = parent.getRoot();
        Path current = root;
        for (int i = 0; i < parent.getNameCount(); i++) {
            current = current == null ? parent.getName(i) : current.resolve(parent.getName(i));
            Optional<BasicFileAttributes> attrs = readPlainIfPresent(current);
            if (attrs.isPresent() && !attrs.orElseThrow().isDirectory()) {
                throw new FileSystemException(current.toString(), null, "not a directory");
            }
        }
    }
}
