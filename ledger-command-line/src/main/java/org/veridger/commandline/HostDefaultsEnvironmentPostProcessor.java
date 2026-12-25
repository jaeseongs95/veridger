// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.nio.file.FileSystems;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.veridger.seed.SeedBundle;

/**
 * Puts the defaults of the host ({@link HostDefaults}) and the instance name of the seed ({@link HostDefaults#INSTANCE}, the
 * {@value InstallDefaults#INSTANCE_NAME} of {@code install-defaults.properties}, the one place it is written) into the environment of
 * the tool, at the lowest precedence, before Spring Boot reads the configuration (registered in {@code META-INF/spring.factories}). It runs before the post-processor of Boot that
 * loads {@code application.properties} and the files named by {@code spring.config.import}, because the import is written with the
 * settings directory of the host in it ({@code ledger.secrets.home} defaults to it) and is resolved while that post-processor runs.
 * Spring Boot's contract for changing the environment before the configuration data is read is {@link EnvironmentPostProcessor}
 * ordered before {@code ConfigDataEnvironmentPostProcessor}
 * (<a href="https://docs.spring.io/spring-boot/how-to/application.html#howto.application.customize-the-environment-or-application-context">Spring Boot documentation</a>).
 */
public class HostDefaultsEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** The name of the property source: it is the one source of the defaults of the host. */
    static final String SOURCE_NAME = "ledgerHostDefaults";

    /** Before {@code ConfigDataEnvironmentPostProcessor} ({@code HIGHEST_PRECEDENCE + 10}). */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        addTo(environment);
    }

    /** Puts the defaults behind everything that the environment has. */
    public static void addTo(ConfigurableEnvironment environment) {
        String programData = environment.getProperty("ProgramData");
        environment.getPropertySources().addLast(
                new Defaults(HostDefaults.settingsPlaceholders(FileSystems.getDefault(), programData)));
    }

    /**
     * The placeholders of the settings directory and the instance name. The seed is read when the name is asked for: a program that
     * only has this module on its class path (the client hook) does not read it at every start.
     */
    private static final class Defaults extends EnumerablePropertySource<Map<String, Object>> {

        private final SeedBundle seed = SeedBundle.packaged();

        Defaults(Map<String, Object> placeholders) {
            super(SOURCE_NAME, placeholders);
        }

        @Override
        public String[] getPropertyNames() {
            return Stream.concat(source.keySet().stream(), Stream.of(HostDefaults.INSTANCE)).toArray(String[]::new);
        }

        @Override
        public @Nullable Object getProperty(String name) {
            return HostDefaults.INSTANCE.equals(name) ? seed.installDefault(InstallDefaults.INSTANCE_NAME) : source.get(name);
        }
    }
}
