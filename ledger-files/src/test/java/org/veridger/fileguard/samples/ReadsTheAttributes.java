// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.fileguard.samples;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;

/** Sample of the guard test: reads the attributes of a kind of file system with readAttributes. */
public final class ReadsTheAttributes {

    public Object posix(Path path) throws IOException {
        return Files.readAttributes(path, PosixFileAttributes.class);
    }

    public Object dos(Path path) throws IOException {
        return Files.readAttributes(path, DosFileAttributes.class);
    }
}
