// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.veridger.hook.HookExitCode;
import org.veridger.hookclient.StateFolder;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The one entry of the application: {@code start <state-folder> <build>}, which the light client gives when it starts the
 * program. It runs the {@link ResidentLife} until it ends and records the exit code. Anything else on the command line is a
 * usage error: the hosts call the light client, never this program.
 */
@Component
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class ResidentRunner implements ApplicationRunner {

    /** The first word of the command line. */
    public static final String START = "start";
    private static final int EXIT_FAILED = 2;

    private final ResidentLife life;
    private final Environment environment;
    private final HookExitCode exitCode;

    @Override
    public void run(ApplicationArguments arguments) {
        List<String> words = arguments.getNonOptionArgs();
        if (words.size() != 3 || !START.equals(words.getFirst())) {
            LOG.error("usage: java -jar ledger-hook-resident.jar start <state-folder> <build> "
                    + "(the hosts run ledger-client-hook.jar, which starts this program)");
            exitCode.record(EXIT_FAILED);
            return;
        }
        try {
            life.run(new StateFolder(Path.of(words.get(1))), words.get(2),
                    environment.getRequiredProperty("local.server.port", Integer.class));
        } catch (IOException | InvalidPathException failure) {
            LOG.error("the resident hook program stops with a failure", failure);
            exitCode.record(EXIT_FAILED);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            exitCode.record(EXIT_FAILED);
        }
    }
}
