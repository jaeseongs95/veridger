// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** A file that another program replaces while the client talks to the server. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ReplacedFile {

    /** Puts another file with these bytes, last changed at another time, in the place of {@code file}. */
    static void replaceWithCopy(Path file, byte[] content) {
        try {
            Path copy = Files.write(file.resolveSibling("copy"), content);
            Files.setLastModifiedTime(copy, FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
            Files.move(copy, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
