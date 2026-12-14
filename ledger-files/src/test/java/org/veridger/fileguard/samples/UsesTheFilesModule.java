// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.fileguard.samples;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import org.veridger.files.FileKind;
import org.veridger.files.FileModes;
import org.veridger.files.FileProtection;

/**
 * Sample of the guard test that the rule must let pass: it takes the kind of the file system, the creation attributes and the
 * protection from ledger-files, reads the basic attributes and the owner, and holds a mode as a value.
 */
public final class UsesTheFilesModule {

    public boolean hasPosixPermissions(FileSystem fileSystem) {
        return FileKind.of(fileSystem) == FileKind.POSIX;
    }

    public Path temporary(Path directory) throws IOException {
        return Files.createTempFile(directory, "x-", ".tmp", FileModes.creation(directory.getFileSystem(), FileModes.PRIVATE));
    }

    public Object protection(Path path) throws IOException {
        return new FileProtection.Posix().openExposure(path);
    }

    public Object basic(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class).size() + Files.getOwner(path).getName();
    }

    public Set<PosixFilePermission> value() {
        return Set.of(PosixFilePermission.OWNER_READ);
    }
}
