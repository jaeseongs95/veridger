// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.testing.RecordingOutput;

/**
 * The installer components for a test that needs no application: the platforms, the renderer and the reader of the options with a
 * real Jakarta validator, assembled by a container that each call opens and closes (the components keep no state). The process
 * user is never asked by what these tests do (they render and validate).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class DeployTestBeans {

    /** A new container with the installer components; the caller closes it. */
    private static AnnotationConfigApplicationContext context() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean(ProcessUser.class, () -> _ -> () -> "tester");
        context.registerBean(CliOutput.class, () -> new RecordingOutput());
        context.registerBean(CliMessages.class, () -> CliMessages.of(List.of("server-messages")));
        context.registerBean(ValidatorFactory.class, () -> Validation.buildDefaultValidatorFactory(),
                definition -> definition.setDestroyMethodName("close"));
        context.registerBean(Validator.class, () -> context.getBean(ValidatorFactory.class).getValidator());
        context.register(DeployFiles.class, HostFiles.class, SystemHostAccounts.class, WindowsAccess.class, LinuxPlatform.class,
                WindowsPlatform.class, ServicePlatforms.class, DeployRenderer.class, DeployInputReader.class,
                InstallDefaults.class, PackagedSeed.class);
        context.refresh();
        return context;
    }

    private static <T> T bean(Class<T> type) {
        try (AnnotationConfigApplicationContext context = context()) {
            return context.getBean(type);
        }
    }

    static ServicePlatforms platforms() {
        return bean(ServicePlatforms.class);
    }

    /** The Linux platform as a container assembles it over the accounts and the files of the host that a test hands in. */
    static LinuxPlatform linux(HostAccounts accounts, HostFiles host) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(HostAccounts.class, () -> accounts);
            context.registerBean(HostFiles.class, () -> host);
            context.register(DeployFiles.class, LinuxPlatform.class);
            context.refresh();
            return context.getBean(LinuxPlatform.class);
        }
    }

    /** The Windows platform as a container assembles it over the doubles of the host that a test hands in. */
    static WindowsPlatform windows(HostAccounts accounts, ProcessUser processUser, WindowsAccess access, HostFiles host,
            CliOutput output, CliMessages messages) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(HostAccounts.class, () -> accounts);
            context.registerBean(ProcessUser.class, () -> processUser);
            context.registerBean(WindowsAccess.class, () -> access);
            context.registerBean(HostFiles.class, () -> host);
            context.registerBean(CliOutput.class, () -> output);
            context.registerBean(CliMessages.class, () -> messages);
            context.register(DeployFiles.class, WindowsPlatform.class);
            context.refresh();
            return context.getBean(WindowsPlatform.class);
        }
    }

    static HostFiles hostFiles() {
        return bean(HostFiles.class);
    }

    /** The defaults of an installation from the seed bundle that the build made (the class path of the tests has it). */
    static InstallDefaults defaults() {
        return bean(InstallDefaults.class);
    }

    static DeployRenderer renderer() {
        return bean(DeployRenderer.class);
    }

    /** The validated parameters of the options (the refusals of the reader are thrown). */
    static DeployParameters parameters(Map<String, String> values) {
        try (AnnotationConfigApplicationContext context = context()) {
            return context.getBean(DeployInputReader.class).parameters(values);
        }
    }

    static List<RenderedFile> render(Map<String, String> values) {
        return renderer().render(parameters(values));
    }
}
