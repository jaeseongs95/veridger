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
     */
    static String placed(Path report, String name) {
        Path source;
        try {
            source = Path.of(name);
        } catch (InvalidPathException noPath) {
            return name;
        }
        if (source.getRoot() != null) {
            return name;
        }
        for (Path folder = report.getParent(); folder != null; folder = folder.getParent()) {
            Path candidate = folder.resolve(source).normalize();
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        return name;
    }
}
