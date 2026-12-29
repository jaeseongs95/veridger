// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.servertool.deploy.HostCommands.CommandResult;

/** Tells why a step of the installation failed: its exit code and the end of what it wrote. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class StepOutput {

    /** The last lines are shown: a program ends with its error, and a log before it can be long. */
    static final int MAX_LINES = 40;

    /** What a terminal acts on instead of showing it: a whole escape sequence, or a control or format character alone. */
    private static final Pattern CONTROL = Pattern.compile("\\x1B\\[[0-?]*[ -/]*[@-~]|[\\p{Cc}\\p{Cf}]");

    /**
     * Refuses a step that failed or did not end in time.
     *
     * @param outputs what the step wrote and may be shown; the caller leaves out an output that can hold a secret
     */
    static void requireSuccess(CommandResult result, String step, String... outputs) throws IOException {
        if (result.timedOut()) {
            throw new IOException(step + " timed out" + shown(outputs));
        }
        if (result.exitCode() != 0) {
            throw new IOException(step + " failed (exit " + result.exitCode() + ")" + shown(outputs));
        }
    }

    /** The last lines of {@code outputs} that are not blank, as the end of a message; nothing when there are none. */
    static String shown(String... outputs) {
        List<String> lines = Arrays.stream(outputs).flatMap(String::lines)
                .map(line -> CONTROL.matcher(line).replaceAll(" ").stripTrailing()).filter(line -> !line.isBlank()).toList();
        if (lines.isEmpty()) {
            return "";
        }
        return ":\n" + String.join("\n", lines.subList(Math.max(0, lines.size() - MAX_LINES), lines.size()));
    }
}
