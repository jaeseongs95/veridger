// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.support;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import org.veridger.files.FileKind;

/**
 * Creates a directory link for security regression tests on every host without skipping on unprivileged Windows:
 * uses {@link Files#createSymbolicLink} where permitted and falls back to an NTFS directory junction
 * ({@code mklink /J}) on ACL file systems.
 */
public final class TestDirectoryLinks {

    private TestDirectoryLinks() {
    }

    public static void create(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            if (FileKind.of(link.getFileSystem()) != FileKind.ACL) {
                throw unavailable;
            }
            Process process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            try {
                String output;
                try (var reader = process.inputReader(UTF_8)) {
                    output = reader.lines().collect(Collectors.joining("\n"));
                }
                int exit = process.waitFor();
                if (exit != 0) {
                    throw new IOException("mklink /J failed (" + exit + "): " + output, unavailable);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                throw new IOException("Interrupted while creating directory junction", interrupted);
            }
        }
    }
}
