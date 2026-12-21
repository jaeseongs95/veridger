// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.veridger.hook.install.HookInstallBootstrap;
import org.veridger.hook.install.HookInstallCommand;
import org.veridger.hook.install.HookInstallOutput;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.Banner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.aot.AotApplicationContextInitializer;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.util.ClassUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * Entry point of {@code java -jar ledger-hook-resident.jar start <state-folder> <build>}, the resident program of the hook that
 * the light client ({@code ledger-client-hook.jar}) starts: the one class that starts the Spring Boot application and hands its
 * exit code to the process. The hosts never run this jar; they run the light client, which carries each call to this program.
 *
 * <p>At build time {@code processAot} invokes {@link #main} without the generated initializer on the classpath, so
 * {@link SpringApplication} runs and {@code SpringApplicationAotProcessor} emits
 * {@code Main__ApplicationContextInitializer}. In the packaged {@code bootJar}, that pre-generated AOT initializer
 * populates a standard {@link GenericApplicationContext} with {@link DefaultApplicationArguments} and exits through
 * {@link SpringApplication#exit(org.springframework.context.ApplicationContext,
 * org.springframework.boot.ExitCodeGenerator...)}, keeping the AOT and dynamic bootstrap contracts identical.
 */
public final class Main {

    /**
     * The one place the hook reads {@code application.properties} from: the jar. A host starts the hook in the directory
     * of the project the user works on, which can be a clone of someone else's repository: a file in {@code ./} or
     * {@code ./config/} must never set the key folder, the account of the key owner or the output of the hook.
     */
    private static final String APPLICATION_PROPERTIES = "classpath:/application.properties";
    private static final String AOT_INITIALIZER = "org.veridger.hook.Main__ApplicationContextInitializer";

    private Main() {}

    public static void main(String[] args) throws Exception {
        System.exit(execute(jarOnlyEnvironment(), Main.class.getClassLoader(), args));
    }

    static int execute(StandardEnvironment environment, ClassLoader loader, String[] args) throws Exception {
        if (args.length > 0 && HookInstallCommand.COMMAND.equals(args[0])) {
            return runInstallHook(environment, List.of(args).subList(1, args.length));
        }
        HookLoggingSystem.initialize(environment.getPropertySources());
        if (ClassUtils.isPresent(AOT_INITIALIZER, loader)) {
            return runAheadOfTime(environment, loader, args);
        }
        return runDynamic(environment, args);
    }

    private static int runInstallHook(StandardEnvironment environment, List<String> args) {
        Map<String, String> hostValues = new LinkedHashMap<>();
        for (String key : List.of("HOME", "USERPROFILE", "LOCALAPPDATA", "XDG_DATA_HOME", "XDG_CONFIG_HOME",
                "SystemRoot", "WINDIR", "PATH", "SHELL", "CLAUDE_CODE_GIT_BASH_PATH", "user.home", "java.home")) {
            String value = environment.getProperty(key);
            if (value != null) {
                hostValues.put(key, value);
            }
        }
        HookInstallOutput output = HookInstallOutput.of(System.out::println, System.err::println);
        SpringApplication application = new SpringApplication(InstallJsonConfiguration.class);
        application.setEnvironment(environment);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        application.setAddCommandLineProperties(false);
        application.setAddConversionService(false);
        application.setRegisterShutdownHook(false);
        application.setInitializers(List.of());
        application.setListeners(List.of());
        try (ConfigurableApplicationContext context = application.run()) {
            return HookInstallBootstrap.runFromHost(args, hostValues, context.getBean(JsonMapper.class), output);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(JacksonAutoConfiguration.class)
    static class InstallJsonConfiguration {}

    private static int runAheadOfTime(StandardEnvironment environment, ClassLoader loader, String[] args)
            throws Exception {
        GenericApplicationContext context = new GenericApplicationContext();
        try {
            context.setEnvironment(environment);
            context.setClassLoader(loader);
            AotApplicationContextInitializer.<GenericApplicationContext>forInitializerClasses(AOT_INITIALIZER)
                    .initialize(context);
            context.refresh();
            ApplicationArguments arguments = new DefaultApplicationArguments(args);
            for (ApplicationRunner runner : context.getBeansOfType(ApplicationRunner.class).values()) {
                runner.run(arguments);
            }
            return SpringApplication.exit(context);
        } finally {
            if (context.isActive()) {
                context.close();
            }
        }
    }

    private static int runDynamic(StandardEnvironment environment, String[] args) {
        SpringApplication application = new SpringApplication(HookApplication.class);
        application.setEnvironment(environment);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        application.setAddCommandLineProperties(false);
        application.setAddConversionService(false);
        application.setRegisterShutdownHook(false);
        application.setInitializers(List.of());
        application.setListeners(List.of());
        ConfigurableApplicationContext context = application.run(args);
        return SpringApplication.exit(context);
    }

    static StandardEnvironment jarOnlyEnvironment() {
        StandardEnvironment environment = new StandardEnvironment();
        try {
            environment.getPropertySources().addLast(new ResourcePropertySource(APPLICATION_PROPERTIES));
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot read " + APPLICATION_PROPERTIES, failure);
        }
        return environment;
    }
}
