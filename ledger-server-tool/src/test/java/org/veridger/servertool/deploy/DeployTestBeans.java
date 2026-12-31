// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.mock.env.MockEnvironment;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.testing.RecordingOutput;

/**
 * The installer components made by hand for a test that needs no context: the platforms, the renderer and the reader of the
 * options with a real Jakarta validator. The components take their collaborators by constructor, so this is what the container
 * does; the accounts and the process user are never asked by what these tests do (they render and validate).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class DeployTestBeans {

    static ServicePlatforms platforms() {
        DeployFiles files = new DeployFiles();
        HostFiles host = new HostFiles(files);
        HostAccounts accounts = new SystemHostAccounts();
        return new ServicePlatforms(List.of(new LinuxPlatform(accounts, host, files),
                new WindowsPlatform(accounts, _ -> () -> "tester", new WindowsAccess(), tools(), host, files, new RecordingOutput(),
                        CliMessages.of(List.of("server-messages")))));
    }

    static WindowsTools tools() {
        return new WindowsTools(new SystemHostCommands(new HostCommandThreads().hostCommandExecutor()),
                new MockEnvironment().withProperty("SystemRoot", Objects.requireNonNullElse(System.getenv("SystemRoot"), "")));
    }

    /** The defaults of an installation from the seed bundle that the build made (the class path of the tests has it). */
    static InstallDefaults defaults() {
        return new InstallDefaults(new PackagedSeed());
    }

    static DeployRenderer renderer() {
        return new DeployRenderer(platforms());
    }

    /** The validated parameters of the options (the refusals of the reader are thrown). */
    static DeployParameters parameters(Map<String, String> values) {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            return new DeployInputReader(factory.getValidator(), platforms(), defaults()).parameters(values);
        }
    }

    static List<RenderedFile> render(Map<String, String> values) {
        return renderer().render(parameters(values));
    }
}
