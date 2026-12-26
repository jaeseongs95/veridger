// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.testing.files.FaultFileSystem;

/** A folder in which another account swaps a new file for its own one right before the file is moved by its path. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SwappedFile {

    /** Writes a file into the folder, whose paths belong to the file system with the swap. */
    @FunctionalInterface
    public interface Write {
        void into(Path folder) throws Exception;
    }

    /**
     * Requires {@code write} to put its own content into place ({@code written}), or to be refused because the file changed, on a
     * host where the swap cannot be kept out. A success with the other content is the failure this looks for.
     */
    public static void assertNeverInstalled(Path folder, Write write, Runnable written) {
        FaultFileSystem swapping = new FaultFileSystem(folder.getFileSystem()).swapsBeforeMove("of another account");
        Throwable refused = catchThrowable(() -> write.into(swapping.wrap(folder)));
        if (refused == null) {
            written.run();
        } else {
            assertThat(refused).hasStackTraceContaining("changed while it was written");
        }
    }
}
