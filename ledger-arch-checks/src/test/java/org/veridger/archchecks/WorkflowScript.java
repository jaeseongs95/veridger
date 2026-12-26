// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Assumptions;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;

/** Runs a shell script of the workflows (.github/scripts) in the shell of this host. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class WorkflowScript {

    /** What a script printed on both outputs, and how it ended. */
    record Ran(int exit, List<String> output) {
    }

    static Ran run(Path folder, String script, Map<String, String> environment, String... arguments)
            throws IOException, InterruptedException {
        Path shell = HostShells.findPosixShell().or(() -> HostShells.findOnPath("sh")).orElse(null);
        Assumptions.assumeTrue(shell != null, "no POSIX shell on this host");
        ProcessBuilder builder = new ProcessBuilder(shell.toString(),
                BuildScriptRulesTest.repoRoot().resolve(".github/scripts").resolve(script).toString());
        builder.command().addAll(List.of(arguments));
        builder.directory(folder.toFile()).redirectErrorStream(true);
        ChildEnvironment.putAll(builder.environment(), environment);
        Process process = builder.start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Ran(process.waitFor(), output.lines().toList());
    }
}
