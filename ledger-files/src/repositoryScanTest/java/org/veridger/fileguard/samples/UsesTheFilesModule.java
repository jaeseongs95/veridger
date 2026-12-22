// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.fileguard.samples;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import org.veridger.files.FileKind;
import org.veridger.files.FileModes;
import org.veridger.files.FileProtection;

/**
 * Sample of the guard test that the rule must let pass: it takes the kind of a volume, the creation attributes and the
 * protection from ledger-files, reads the basic attributes and the owner, and holds a mode as a value. It is a filter that
 * accepts a folder whose new files are private to its owner.
 */
public final class UsesTheFilesModule implements DirectoryStream.Filter<Path> {

    @Override
    public boolean accept(Path directory) throws IOException {
        if (FileKind.of(directory) != FileKind.POSIX || !Files.readAttributes(directory, BasicFileAttributes.class).isDirectory()) {
            return false;
        }
        Path created = Files.createTempFile(directory, "x-", ".tmp", FileModes.creation(directory, FileModes.PRIVATE));
        try {
            Set<PosixFilePermission> missing = EnumSet.of(PosixFilePermission.OWNER_READ);
            if (Files.isReadable(created)) {
                missing.remove(PosixFilePermission.OWNER_READ);
            }
            return missing.isEmpty() && new FileProtection.Posix().openExposure(created).isEmpty()
                    && Objects.equals(Files.getOwner(created), Files.getOwner(directory));
        } finally {
            Files.delete(created);
        }
    }
}
