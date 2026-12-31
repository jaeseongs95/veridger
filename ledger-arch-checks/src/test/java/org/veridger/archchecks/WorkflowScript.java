// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Assumptions;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.HostShells;

/** Runs a shell script of the workflows (.github/scripts) in the shell of this host. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class WorkflowScript {

    /** What a script printed on both outputs, and how it ended. */
    record Ran(int exit, List<String> output) {
    }

    static Ran run(Path folder, String script, Map<String, String> environment, String... arguments)
            throws IOException, InterruptedException {
        // the workflows start each script with Bash
        Path shell = HostShells.findBash().orElse(null);
        Assumptions.assumeTrue(shell != null, "no Bash on this host");
        List<String> command = new ArrayList<>(List.of(shell.toString(),
                BuildScriptRulesTest.repoRoot().resolve(".github/scripts").resolve(script).toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(folder.toFile()).redirectErrorStream(true);
        ChildEnvironment.putAll(builder.environment(), environment);
        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(builder);
            process.getOutputStream().close();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new Ran(process.waitFor(), output.lines().toList());
        }
    }
}
