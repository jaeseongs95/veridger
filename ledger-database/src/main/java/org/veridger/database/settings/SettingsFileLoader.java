// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.settings;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.env.PropertySourceLoader;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.Resource;
import org.yaml.snakeyaml.composer.ComposerException;
import org.yaml.snakeyaml.constructor.ConstructorException;
import org.yaml.snakeyaml.constructor.DuplicateKeyException;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * The YAML loader of Spring Boot, with a failure that shows nothing of the file ({@link UnreadableSettingsException}). The message
 * of the parser quotes the line it stopped at. Registered in META-INF/spring.factories ahead of the loader of Boot, so every
 * settings file of a program that has this module is read through it.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class SettingsFileLoader implements PropertySourceLoader {

    private final YamlPropertySourceLoader yaml = new YamlPropertySourceLoader();

    @Override
    public String[] getFileExtensions() {
        return yaml.getFileExtensions();
    }

    @Override
    public List<PropertySource<?>> load(String name, Resource resource) {
        try {
            return yaml.load(name, resource);
        } catch (IOException unreadable) {
            throw refusal(resource, null, null, UnreadableSettingsException.Problem.ACCESS);
        } catch (MarkedYAMLException invalid) {
            throw refusal(resource, invalid.getProblemMark(), invalid.getContextMark(), problem(invalid));
        } catch (YAMLException | IllegalArgumentException | IllegalStateException invalid) {
            // the other failures of the parser and of the values (!!int of a word) can name the text they stopped at as well
            throw refusal(resource, null, null, invalid.getCause() instanceof CharacterCodingException
                    ? UnreadableSettingsException.Problem.ENCODING : UnreadableSettingsException.Problem.VALUE);
        }
    }

    private static UnreadableSettingsException.Problem problem(MarkedYAMLException invalid) {
        return switch (invalid) {
            case DuplicateKeyException _ -> UnreadableSettingsException.Problem.DUPLICATE_KEY;
            case ConstructorException _ -> UnreadableSettingsException.Problem.VALUE;
            case ComposerException _ -> UnreadableSettingsException.Problem.ANCHOR;
            default -> UnreadableSettingsException.Problem.SYNTAX;
        };
    }

    private static UnreadableSettingsException refusal(Resource resource, @Nullable Mark problem, @Nullable Mark context,
            UnreadableSettingsException.Problem why) {
        String file;
        try {
            file = resource.isFile() ? resource.getFile().getAbsolutePath() : resource.getDescription();
        } catch (IOException gone) {
            file = resource.getDescription();
        }
        return new UnreadableSettingsException(file, line(problem), line(context), why);
    }

    private static int line(@Nullable Mark mark) {
        return mark == null ? 0 : mark.getLine() + 1;
    }
}
