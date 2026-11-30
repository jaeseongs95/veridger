// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.fileguard.samples;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;

/** Sample of the guard test: names the view of each kind of file system as the argument of getFileAttributeView. */
public final class NamesTheViews {

    public Object posix(Path path) {
        return Files.getFileAttributeView(path, PosixFileAttributeView.class);
    }

    public Object acl(Path path) {
        return Files.getFileAttributeView(path, AclFileAttributeView.class);
    }

    public Object dos(Path path) {
        return Files.getFileAttributeView(path, DosFileAttributeView.class);
    }
}
