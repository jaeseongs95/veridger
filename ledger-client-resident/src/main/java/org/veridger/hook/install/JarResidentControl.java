// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadFactory;
import lombok.RequiredArgsConstructor;

/** Stops and starts the resident program by running its jar. */
@RequiredArgsConstructor
public final class JarResidentControl implements HookInstallEnvironment.ResidentControl {
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private final ThreadFactory readers;

    @Override
    public int stop(Path javaExecutable, Path hookJar) throws IOException, InterruptedException {
        List<String> command = List.of(javaExecutable.toString(), "-jar", hookJar.toString(), "stop");
        return SystemHookAutostart.runCommand(command, TIMEOUT, null, readers).exitCode();
    }

    @Override
    public int start(Path javaExecutable, List<String> jvmFlags, Path hookJar) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(javaExecutable.toString());
        command.addAll(jvmFlags);
        command.add("-jar");
        command.add(hookJar.toString());
        command.add("start");
        return SystemHookAutostart.runCommand(command, TIMEOUT, null, readers).exitCode();
    }
}
