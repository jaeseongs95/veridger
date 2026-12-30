// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Shared test helper for creating a directory link without skipping on unprivileged Windows hosts: always tries the standard
 * NIO {@link Files#createSymbolicLink(Path, Path, java.nio.file.attribute.FileAttribute[])} API first and falls back to an
 * NTFS directory junction ({@code cmd.exe /d /c mklink /J}) only when symlink creation fails and an executable {@code cmd.exe}
 * is available on the host. A path that cmd.exe would read as more than a path is refused before cmd.exe starts.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DirectoryLinks {

    /** The characters that cmd.exe acts on in its command line. */
    private static final Pattern CMD_METACHARACTER = Pattern.compile("[&|<>^%!]");

    /** Creates a directory link at {@code link} pointing to {@code target}. */
    public static void createDirectoryLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            Path cmdExe = HostShells.findCmdExe().orElseThrow(
                    () -> unavailable instanceof IOException io ? io : new IOException(unavailable));
            createJunction(cmdExe, link, target, unavailable);
        }
    }

    /**
     * Makes the junction with {@code cmdExe} after a symbolic link could not be made. A failure keeps both reasons: the
     * exception of the link as the cause, and what {@code cmdExe} printed in the message.
     */
    static void createJunction(Path cmdExe, Path link, Path target, Exception unavailable) throws IOException {
        Process process = new ProcessBuilder(junctionCommand(cmdExe, link, target))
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

    /** The command that makes a junction at {@code link} to {@code target}. */
    static List<String> junctionCommand(Path cmdExe, Path link, Path target) throws IOException {
        for (Path path : List.of(link, target)) {
            if (CMD_METACHARACTER.matcher(path.toString()).find()) {
                throw new IOException("cmd.exe would not read this as a path, so no junction is made: " + path);
            }
        }
        return List.of(cmdExe.toString(), "/d", "/c", "mklink", "/J", link.toString(), target.toString());
    }
}
