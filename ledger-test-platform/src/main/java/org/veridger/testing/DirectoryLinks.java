// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Shared test helper for creating a directory link without skipping on unprivileged Windows hosts: always tries the standard
 * NIO {@link Files#createSymbolicLink(Path, Path, java.nio.file.attribute.FileAttribute[])} API first and falls back to an
 * NTFS directory junction ({@code cmd.exe /d /c mklink /J}) only when symlink creation fails and an executable {@code cmd.exe}
 * is available on the host.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DirectoryLinks {

    /** Creates a directory link at {@code link} pointing to {@code target}. */
    public static void createDirectoryLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            Path cmdExe = HostShells.findCmdExe().orElseThrow(
                    () -> unavailable instanceof IOException io ? io : new IOException(unavailable));
            Process process = new ProcessBuilder(cmdExe.toString(), "/d", "/c", "mklink", "/J",
                    link.toString(), target.toString())
                    .redirectErrorStream(true)
                    .start();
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
