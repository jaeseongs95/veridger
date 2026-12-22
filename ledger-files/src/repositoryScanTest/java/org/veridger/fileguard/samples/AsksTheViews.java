// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.fileguard.samples;

import java.nio.file.FileSystem;
import java.util.function.Predicate;

/** Sample of the guard test: asks the file system which attribute views it supports. */
public final class AsksTheViews implements Predicate<FileSystem> {

    @Override
    public boolean test(FileSystem fileSystem) {
        return fileSystem.supportedFileAttributeViews().contains("posix");
    }
}
