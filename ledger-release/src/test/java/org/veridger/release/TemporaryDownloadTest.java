// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.PinnedDirectory;

class TemporaryDownloadTest {

    @Test
    @DisplayName("A temporary file that cannot be deleted is added to the unchecked failure that ended the download and does not replace it")
    void cleanupFailureNeverReplacesTheFirstFailure(@TempDir Path dir) throws IOException {
        IllegalStateException first = new IllegalStateException("first failure");

        Throwable thrown;
        try (PinnedDirectory folder = PinnedDirectory.open(dir)) {
            thrown = catchThrowable(() -> {
                try (TemporaryDownload download = new TemporaryDownload(folder)) {
                    download.create().close();
                    // a folder with a file in it takes the place of the temporary file, so that its deletion fails
                    Path temporary = onlyEntry(dir);
                    Files.delete(temporary);
                    Files.createDirectory(temporary);
                    Files.createFile(temporary.resolve("child"));
                    throw first;
                }
            });
        }

        assertThat(thrown).isSameAs(first);
        assertThat(first.getSuppressed()).singleElement().isInstanceOf(IOException.class);
    }

    @Test
    @DisplayName("A temporary file is deleted on close until it is put in its place")
    void deletesUntilPlaced(@TempDir Path dir) throws IOException {
        try (PinnedDirectory folder = PinnedDirectory.open(dir)) {
            try (TemporaryDownload abandoned = new TemporaryDownload(folder)) {
                abandoned.create().close();
                assertThat(onlyEntry(dir)).isRegularFile();
            }
            assertThat(dir).isEmptyDirectory();

            try (TemporaryDownload finished = new TemporaryDownload(folder)) {
                try (OutputStream out = finished.create()) {
                    out.write(7);
                }
                finished.placeAs("artifact.jar");
            }
        }
        assertThat(onlyEntry(dir)).hasFileName("artifact.jar").hasBinaryContent(new byte[] {7});
    }

    private static Path onlyEntry(Path dir) throws IOException {
        try (Stream<Path> entries = Files.list(dir)) {
            return assertThat(entries.toList()).singleElement().actual();
        }
    }
}
