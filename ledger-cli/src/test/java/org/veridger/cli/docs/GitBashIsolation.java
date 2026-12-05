// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.veridger.testing.ChildEnvironment;

/**
 * The environment in which a run of the hook installer finds no Git Bash of this machine (I-0136). Claude Code ignores a
 * {@code CLAUDE_CODE_GIT_BASH_PATH} that names no {@code bash.exe}, and the installer does the same and looks for Git Bash itself: in
 * the folder of the {@code git.exe} on the PATH and in the usual folders under {@code ProgramFiles} (a 64-bit child takes it from
 * {@code ProgramW6432}), {@code ProgramFiles(x86)} and {@code LOCALAPPDATA\Programs}. A test that needs "no Git Bash" cannot name a missing file any more: it takes these places away.
 * {@link #apply(ProcessBuilder, Path)} points both Program Files variables at an empty folder of the test and drops from the PATH
 * every folder that holds a {@code git.exe}; the run takes its {@code LOCALAPPDATA} from the test, as the runs of the installer do.
 */
final class GitBashIsolation {

    private GitBashIsolation() {
    }

    /** Takes the Git of this machine out of the places that the installer searches (the PATH and both Program Files folders). */
    static void apply(ProcessBuilder builder, Path tmp) throws IOException {
        Map<String, String> environment = builder.environment();
        Path programs = Files.createDirectories(tmp.resolve("no-program-files"));
        // a 64-bit child gets its ProgramFiles from ProgramW6432: both are set, or the real Program Files is back in the child
        ChildEnvironment.put(environment, "ProgramFiles", programs.toString());
        ChildEnvironment.put(environment, "ProgramW6432", programs.toString());
        ChildEnvironment.put(environment, "ProgramFiles(x86)", programs.toString());
        List<String> pathNames = new ArrayList<>();
        for (String name : environment.keySet()) {
            if ("PATH".equalsIgnoreCase(name)) {
                pathNames.add(name);
            }
        }
        for (String name : pathNames) {
            environment.put(name, withoutGit(environment.get(name)));
        }
    }

    /** A PATH value without the folders that hold a {@code git.exe}. */
    static String withoutGit(String path) {
        return Arrays.stream(path.split(";")).filter(folder -> !holdsGit(folder)).collect(Collectors.joining(";"));
    }

    private static boolean holdsGit(String folder) {
        if (folder.isBlank()) {
            return false;
        }
        try {
            return Files.isRegularFile(Path.of(folder.strip().replace("\"", "")).resolve("git.exe"));
        } catch (InvalidPathException notAFolder) {
            return false;
        }
    }
}
