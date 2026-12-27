// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The source files that an lcov report names: a name that the report holds, never a word of the command line. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class LcovSources {

    /**
     * A source file that lcov names relative to the folder in which the tests ran: the file of that name in the nearest folder
     * above the report that has one, so {@code src/index.js} of two packages are two files. Without such a file it is the name.
     * The path of the report is absolute, as {@link TestFileSet#expand} gives it from the folder of the call.
     *
     * <p>Every name, also an absolute one, comes back in one form (no {@code .} steps, no {@code ..} step that can be taken,
     * {@code /} between the parts), so that reports that write one file in different ways count its lines once. The name is put
     * in that form as a text: an absolute one is not looked up, as it may lead to another computer.
     */
    static String placed(Path report, String name) {
        Path source;
        try {
            source = Path.of(name).normalize();
        } catch (InvalidPathException noPath) {
            return name;
        }
        if (source.getRoot() == null) {
            for (Path folder = report.getParent(); folder != null; folder = folder.getParent()) {
                Path candidate = folder.resolve(source).normalize();
                if (Files.isRegularFile(candidate)) {
                    return written(candidate);
                }
            }
        }
        return written(source);
    }

    private static String written(Path path) {
        return path.toString().replace(path.getFileSystem().getSeparator(), "/");
    }
}
