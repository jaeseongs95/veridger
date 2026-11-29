// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.fileguard.samples;

import java.nio.file.FileSystem;

/** Sample of the guard test: asks the file system which attribute views it supports. */
public final class AsksTheViews {

    public boolean hasPosix(FileSystem fileSystem) {
        return fileSystem.supportedFileAttributeViews().contains("posix");
    }
}
