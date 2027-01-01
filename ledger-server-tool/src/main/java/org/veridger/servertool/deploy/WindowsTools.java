// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertyResolver;
import org.springframework.stereotype.Component;
import org.veridger.files.PathGuards;
import org.veridger.servertool.deploy.HostCommands.CommandResult;
import org.veridger.servertool.deploy.HostCommands.CommandSpec;

/** What the JDK cannot do with the access rights of Windows, done by a tool that Windows brings for it. */
@Component
@RequiredArgsConstructor
public class WindowsTools {

    private static final Duration TIMEOUT = Duration.ofMinutes(1);
    private static final long OUTPUT_BYTES = 4096;

    private final HostCommands commands;
    private final Environment environment;

    /**
     * The folder of the system tools of Windows, below the {@code SystemRoot} that {@code environment} names; empty where it
     * names no absolute folder that a path of a command may name, as on a host without Windows.
     */
    public static Optional<Path> systemDirectory(PropertyResolver environment) {
        String systemRoot = environment.getProperty("SystemRoot");
        if (systemRoot == null) {
            return Optional.empty();
        }
        try {
            Path windows = PathGuards.userPath(systemRoot);
            return windows.isAbsolute() ? Optional.of(windows.resolve("System32")) : Optional.empty();
        } catch (InvalidPathException refused) {
            return Optional.empty();
        }
    }

    /** Makes the administrators the owner of {@code path}, also of a path whose ACL gives them nothing. */
    void takeOwnership(Path path) throws IOException {
        String takeown = systemDirectory(environment)
                .orElseThrow(() -> new IOException("the environment variable SystemRoot names no absolute Windows folder"))
                .resolve("takeown.exe").toString();
        List<String> command = List.of(takeown, "/f", path.toString(), "/a");
        try {
            CommandResult result = commands.run(new CommandSpec(command, path.toAbsolutePath().getParent(), Map.of(),
                    CommandSpec.INJECTION_PREFIXES, TIMEOUT, OUTPUT_BYTES, null, null));
            if (!result.succeeded()) {
                throw new AccessDeniedException(path.toString(), null, result.stderr().strip());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted while " + path + " was taken over");
        }
    }
}
