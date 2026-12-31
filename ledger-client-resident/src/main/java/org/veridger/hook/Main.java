// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ThreadFactory;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.veridger.files.CommandOutput;
import org.veridger.hook.install.HookAutostart;
import org.veridger.hook.install.HookConfigMerger;
import org.veridger.hook.install.HookInstallBootstrap;
import org.veridger.hook.install.HookInstallCommand;
import org.veridger.hook.install.HookInstallEnvironment;
import org.veridger.hook.install.HookInstallOutput;
import org.veridger.hook.install.HookInstallWorkflow;
import org.veridger.hook.install.JarResidentControl;

/**
 * Entry point of {@code java -jar ledger-hook-resident.jar start <state-folder> <build>}, the resident program of the hook that
 * the light client ({@code ledger-client-hook.jar}) starts, and of {@code install-hook}, which the installers run. The hosts never
 * run this jar; they run the light client, which carries each call to this program.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Main {

    /**
     * The settings that neither a file nor the environment may change: options of the command line come before both. The one
     * settings file is the one in the jar, because a host starts the hook in the directory of the project that the user works on,
     * which can be a clone of someone else's repository: a file in {@code ./} or {@code ./config/} must never set the key folder,
     * the account of the key owner or the output of the hook. The program answers on the loopback only, at a port that the
     * operating system picks.
     */
    private static final List<String> FIXED_SETTINGS = List.of(
            "--spring.config.location=classpath:/application.properties",
            "--server.address=127.0.0.1",
            "--server.port=0");

    public static void main(String[] args) {
        System.exit(run(args));
    }

    /** Runs the program with these words and returns the exit code of the process. */
    static int run(String... args) {
        if (args.length > 0 && HookInstallCommand.COMMAND.equals(args[0])) {
            return install(List.of(args).subList(1, args.length));
        }
        SpringApplication application = new SpringApplication(HookApplication.class);
        // Spring Boot turns the desktop off for a program that does not ask for it, and the icon of the program is there
        application.setHeadless(false);
        return SpringApplication.exit(application.run(withFixedSettings(args)));
    }

    private static int install(List<String> args) {
        SpringApplication application = new SpringApplication(InstallConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        try (ConfigurableApplicationContext context = application.run(withFixedSettings())) {
            return context.getBean(HookInstallCommand.class).run(args,
                    HookInstallOutput.of(CommandOutput.on(System.out, System.console())::println,
                            CommandOutput.on(System.err, System.console())::println));
        }
    }

    private static String[] withFixedSettings(String... args) {
        return Stream.concat(Stream.of(args), FIXED_SETTINGS.stream()).toArray(String[]::new);
    }

    /**
     * What the installer takes from the environment. Windows does not regard the case of the name of a variable and calls
     * {@code PATH} {@code Path}, but the map of the environment that Spring reads does regard it.
     */
    static Map<String, String> hostValues(ConfigurableEnvironment environment) {
        Map<String, Object> variables = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        variables.putAll(environment.getSystemEnvironment());
        Map<String, String> hostValues = new LinkedHashMap<>();
        for (String key : List.of("HOME", "USERPROFILE", "LOCALAPPDATA", "XDG_DATA_HOME", "XDG_CONFIG_HOME",
                "SystemRoot", "WINDIR", "PATH", "SHELL", "user.home", "java.home")) {
            String value = environment.getProperty(key);
            Object variable = value != null ? value : variables.get(key);
            if (variable != null) {
                hostValues.put(key, variable.toString());
            }
        }
        return hostValues;
    }

    /**
     * The beans of {@code install-hook}. It is no {@code @Configuration}, so the component scan of the resident program does not take
     * it up and the program that serves the hosts makes none of them.
     */
    @ImportAutoConfiguration(JacksonAutoConfiguration.class)
    @Import({ HookConfigMerger.class, HookInstallWorkflow.class, HookInstallCommand.class })
    static class InstallConfiguration {

        /** A {@code @Bean} method because the folders are computed from the property sources of the user. */
        @Bean
        HookInstallBootstrap.InstallFolders installFolders(ConfigurableEnvironment environment) {
            return HookInstallBootstrap.folders(hostValues(environment));
        }

        /** The threads that read the outputs of the commands. A {@code @Bean} method because the factory is a class of Spring. */
        @Bean
        ThreadFactory commandOutputReaders() {
            CustomizableThreadFactory readers = new CustomizableThreadFactory("hook-command-");
            readers.setDaemon(true);
            return readers;
        }

        /** A {@code @Bean} method because the autostart is made by a factory of the package that owns it. */
        @Bean
        HookAutostart hookAutostart(HookInstallBootstrap.InstallFolders folders, ThreadFactory readers) {
            return HookInstallBootstrap.autostart(folders, readers);
        }

        /** A {@code @Bean} method because this context takes its classes by name. */
        @Bean
        HookInstallEnvironment.ResidentControl residentControl(ThreadFactory readers) {
            return new JarResidentControl(readers);
        }

        @Bean
        HookInstallEnvironment hookInstallEnvironment(HookInstallBootstrap.InstallFolders folders, HookAutostart autostart,
                HookInstallEnvironment.ResidentControl residentControl, ThreadFactory readers) {
            return HookInstallBootstrap.environment(folders, autostart, residentControl, readers);
        }
    }
}
