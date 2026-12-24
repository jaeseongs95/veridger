// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Deletes a folder with everything in it. A link in it is deleted as a link; what it leads to stays. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class FolderTree extends SimpleFileVisitor<Path> {

    static void delete(Path folder) throws IOException {
        Files.walkFileTree(folder, new FolderTree());
    }

    @Override
    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
        try {
            Files.delete(file);
        } catch (AccessDeniedException readOnly) {
            // the product keeps sealed attachments read-only, and Windows deletes no such file
            if (!file.toFile().setWritable(true)) {
                throw readOnly;
            }
            Files.delete(file);
        }
        return FileVisitResult.CONTINUE;
    }

    @Override
    public FileVisitResult postVisitDirectory(Path folder, @Nullable IOException failure) throws IOException {
        if (failure != null) {
            throw failure;
        }
        Files.delete(folder);
        return FileVisitResult.CONTINUE;
    }
}
