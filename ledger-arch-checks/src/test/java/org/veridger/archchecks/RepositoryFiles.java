// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The files of a folder of the repository, for the rules that read them. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class RepositoryFiles {

    /**
     * The regular files under the folder, sorted. A folder with a skipped name is never entered: a build or a test run that goes on
     * at the same time makes and deletes files in such folders, and a walk that entered one would fail on a file that has gone.
     */
    static List<Path> under(Path folder, Set<String> skipped) {
        List<Path> found = new ArrayList<>();
        try {
            Files.walkFileTree(folder, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                    return !directory.equals(folder) && skipped.contains(directory.getFileName().toString())
                            ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (!skipped.contains(file.getFileName().toString()) && Files.isRegularFile(file)) {
                        found.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found.stream().sorted().toList();
    }
}
