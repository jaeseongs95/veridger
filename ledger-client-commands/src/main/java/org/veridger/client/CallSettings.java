// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.config.ConfigDataException;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.DescriptiveResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.util.ResourceUtils;
import org.springframework.util.StringUtils;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.HostDefaultsEnvironmentPostProcessor;
import org.veridger.hookclient.CommandRequest;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * The settings of one call, in the order of Spring Boot: the options with a dot, the system properties, the environment variables,
 * the settings files ({@code application.properties} and {@code application.yaml} in the folder of the call and in its folder
 * {@code config}, or what {@code spring.config.*} names), and the folder {@code mcp} of the secret store, which has the token that
 * {@code mcp-check} presents when it runs on the computer of the server. Nothing in them comes from the process that runs the command.
 */
final class CallSettings extends StandardEnvironment {

    /** The folder of the secret store, as the settings of the server commands name it (application.properties of ledger-server-tool). */
    static final String SECRETS = "${ledger.secrets.directory:${ledger.secrets.home:${ledger.host.settings-prefix}"
            + "${ledger.secrets.instance}${ledger.host.settings-suffix}}/secrets}/mcp";

    private CallSettings() {
    }

    /** No settings but these, for a program part whose settings are not those of its process. */
    static ConfigurableEnvironment only(PropertySource<?> settings) {
        CallSettings alone = new CallSettings();
        alone.getPropertySources().addLast(settings);
        return alone;
    }

    static ConfigurableEnvironment of(CommandRequest request) {
        CallSettings settings = new CallSettings();
        settings.setConversionService(new ApplicationConversionService());
        MutablePropertySources sources = settings.getPropertySources();
        sources.addLast(new SimpleCommandLinePropertySource(request.arguments().toArray(String[]::new)));
        sources.addLast(new MapPropertySource(SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME, texts(request.properties())));
        sources.addLast(new SystemEnvironmentPropertySource(SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, texts(request.variables())));
        HostDefaultsEnvironmentPostProcessor.addTo(settings);
        Path folder = Path.of(request.folder());
        readFiles(settings, folder);
        Path secrets = folder.resolve(settings.resolveRequiredPlaceholders(SECRETS));
        // the folder is there on the computer of the server only, and only the account of the server sees it
        if (Files.isDirectory(secrets)) {
            sources.addLast(new ConfigTreePropertySource("secrets", secrets,
                    ConfigTreePropertySource.Option.AUTO_TRIM_TRAILING_NEW_LINE));
        }
        return settings;
    }

    /** Adds the settings files as Spring Boot finds them for a program that is started in this folder. */
    private static void readFiles(ConfigurableEnvironment settings, Path folder) {
        try {
            ConfigDataEnvironmentPostProcessor.applyTo(settings, new CallFiles(folder), null);
        } catch (ConfigDataException | BindException | IllegalStateException refused) {
            throw new FailureException(ClientErrorCode.SETTINGS_FILE_INVALID, refused, String.valueOf(refused.getMessage()));
        } catch (YAMLException | IllegalArgumentException unreadable) {
            // the message of a parser shows the lines of the file, which can hold a secret
            throw new FailureException(ClientErrorCode.SETTINGS_FILE_INVALID, unreadable, unreadable.getClass().getSimpleName());
        }
    }

    /** The files of a call: a relative path starts at its folder, and the class path has none of the settings of this process. */
    private static final class CallFiles extends DefaultResourceLoader {

        private static final String CALL_SETTINGS = "call-settings/";

        private final Path folder;

        CallFiles(Path folder) {
            super(CallSettings.class.getClassLoader());
            this.folder = folder;
        }

        @Override
        public Resource getResource(String location) {
            if (location.startsWith(CLASSPATH_URL_PREFIX)) {
                String name = StringUtils.cleanPath(CALL_SETTINGS
                        + StringUtils.trimLeadingCharacter(location.substring(CLASSPATH_URL_PREFIX.length()), '/'));
                // a name that climbs out of the folder of the call settings would reach the settings of this process
                return name.startsWith(CALL_SETTINGS) ? new ClassPathResource(name, getClassLoader())
                        : new DescriptiveResource(location);
            }
            String path = location.startsWith(ResourceUtils.FILE_URL_PREFIX)
                    ? location.substring(ResourceUtils.FILE_URL_PREFIX.length()) : "/";
            return path.startsWith("/") ? super.getResource(location) : new FileSystemResource(folder.resolve(path));
        }
    }

    private static Map<String, Object> texts(Map<String, String> texts) {
        return new HashMap<>(texts);
    }

    /** The settings of this process stay out. */
    @Override
    protected void customizePropertySources(MutablePropertySources propertySources) {
        // the factory methods add the sources
    }
}
