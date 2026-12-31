// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.veridger.servertool.deploy.HostCommands.CommandResult;
import org.veridger.servertool.deploy.HostCommands.CommandSpec;

/** What the JDK cannot do with the access rights of Windows, done by the tools that Windows brings for it. */
@Component
@RequiredArgsConstructor
public class WindowsTools {

    private static final Duration TIMEOUT = Duration.ofMinutes(1);
    private static final long OUTPUT_BYTES = 4096;

    private final HostCommands commands;
    private final Environment environment;

    /**
     * Keeps the entries of the folders above out of {@code folder}. The JDK writes an ACL without that protection, so whatever
     * rewrites the ACL later (a hand-typed {@code icacls /grant}) would bring them back, for everything below the folder too.
     * Called after each ACL that the JDK writes there; what the entries of the folders above left below it goes away with it.
     * The entries that the folder holds are kept ({@code d}, not {@code r}): Windows takes one that the folder above hands down
     * alike for an inherited one, such as that of SYSTEM below a folder of the system.
     */
    void keepOutInherited(Path folder) throws IOException {
        run("icacls.exe", folder, folder.toString(), "/inheritance:d", "/q");
    }

    /** Makes the administrators the owner of {@code path}, also of a path whose ACL gives them nothing. */
    void takeOwnership(Path path) throws IOException {
        run("takeown.exe", path, "/f", path.toString(), "/a");
    }

    private void run(String tool, Path path, String... arguments) throws IOException {
        Path program = Path.of(environment.getRequiredProperty("SystemRoot"), "System32", tool);
        List<String> command = Stream.concat(Stream.of(program.toString()), Stream.of(arguments)).toList();
        try {
            CommandResult result = commands.run(new CommandSpec(command, path.toAbsolutePath().getParent(), Map.of(),
                    CommandSpec.INJECTION_PREFIXES, TIMEOUT, OUTPUT_BYTES, null, null));
            if (!result.succeeded()) {
                throw new AccessDeniedException(path.toString(), null, result.stderr().strip());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted while " + tool + " ran for " + path);
        }
    }
}
