// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.settings;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.InvalidPropertiesFormatException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.PropertySourceLoader;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.Resource;

/**
 * The {@code .properties} and XML loader of Spring Boot, with a failure that shows nothing of the file.
 *
 * <p>It also keeps the order of Spring Boot: the loaders, in their order, decide which of two files of one place wins, and
 * {@code .properties} ranks above {@code .yml}. So it is registered in META-INF/spring.factories before {@link SettingsFileLoader}.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class SettingsPropertiesFileLoader implements PropertySourceLoader {

    private final PropertiesPropertySourceLoader properties = new PropertiesPropertySourceLoader();

    @Override
    public String[] getFileExtensions() {
        return properties.getFileExtensions();
    }

    @Override
    public List<PropertySource<?>> load(String name, Resource resource) {
        return load(name, resource, null);
    }

    @Override
    public List<PropertySource<?>> load(String name, Resource resource, @Nullable Charset encoding) {
        try {
            return properties.load(name, resource, encoding);
        } catch (InvalidPropertiesFormatException invalid) {
            // the XML parser names the entity or the element it stopped at
            throw UnreadableSettingsException.of(resource, UnreadableSettingsException.Problem.SYNTAX);
        } catch (IOException unreadable) {
            throw UnreadableSettingsException.of(resource, UnreadableSettingsException.Problem.ACCESS);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw UnreadableSettingsException.of(resource, UnreadableSettingsException.Problem.SYNTAX);
        }
    }
}
