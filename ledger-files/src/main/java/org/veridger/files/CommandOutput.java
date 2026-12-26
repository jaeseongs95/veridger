// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.Console;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The encoding of what a command writes for a person, on both of its streams: the one of the terminal, and UTF-8 where the
 * command runs without one, whatever default the JVM was given, because its output is read by another program or kept in a file. The
 * log lines of Spring Boot on the console follow the same rule, so a stream never holds two encodings.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CommandOutput {

    /** {@code stream} (a standard stream of the process) in that encoding; {@code console} is the {@code System.console()} of it. */
    public static PrintStream on(PrintStream stream, @Nullable Console console) {
        return new PrintStream(stream, true, console == null ? StandardCharsets.UTF_8 : console.charset());
    }
}
