// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import org.veridger.files.PinnedDirectory;

/**
 * The temporary file of one download inside the pinned folder of its target. Closing deletes it unless it was put in its place;
 * as the resource of a {@code try}, a failure of that deletion is added to the failure that ended the download and never
 * replaces it.
 */
final class TemporaryDownload implements AutoCloseable {

    private final PinnedDirectory folder;
    private final String temporaryName = ".veridger-dl-" + UUID.randomUUID() + ".tmp";
    private boolean present;

    TemporaryDownload(PinnedDirectory folder) {
        this.folder = folder;
    }

    /** Creates the file, which must not exist yet, and opens it without following a link. */
    OutputStream create() throws IOException {
        folder.verifyUnchanged();
        OutputStream out = Files.newOutputStream(folder.path().resolve(temporaryName), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        present = true;
        return out;
    }

    /** Moves the finished file to {@code name} in the same folder, replacing a regular file of that name. */
    void placeAs(String name) throws IOException {
        folder.moveWithin(temporaryName, name);
        present = false;
    }

    @Override
    public void close() throws IOException {
        if (present) {
            folder.deleteIfExists(temporaryName);
        }
    }
}
