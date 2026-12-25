// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.veridger.commandline.HostDefaultsEnvironmentPostProcessor;
import org.veridger.hookclient.CommandRequest;

/**
 * The settings of one call, in the order of Spring Boot: the options with a dot, the system properties, the environment variables,
 * and the folder {@code mcp} of the secret store, which has the token that {@code mcp-check} presents when it runs on the computer
 * of the server. Nothing in them comes from the process that runs the command.
 */
final class CallSettings extends StandardEnvironment {

    /** The folder of the secret store, as the settings of the server commands name it (application.properties of ledger-server-tool). */
    private static final String SECRETS = "${ledger.secrets.directory:${ledger.secrets.home:${ledger.host.settings-prefix}"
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
        Path secrets = Path.of(request.folder()).resolve(settings.resolveRequiredPlaceholders(SECRETS));
        // the folder is there on the computer of the server only, and only the account of the server sees it
        if (Files.isDirectory(secrets)) {
            sources.addLast(new ConfigTreePropertySource("secrets", secrets,
                    ConfigTreePropertySource.Option.AUTO_TRIM_TRAILING_NEW_LINE));
        }
        return settings;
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
