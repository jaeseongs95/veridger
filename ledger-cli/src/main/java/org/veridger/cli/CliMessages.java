// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.List;

import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.stereotype.Component;

/** Every user-visible text comes from the one MessageSource. */
@Component
public class CliMessages {

    private final MessageSource messageSource;

    public CliMessages(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    /**
     * The messages of a program that runs before, or without, its application context ({@link CliHelp},
     * {@link StandaloneCommand}): its bundles read as Spring Boot reads {@code spring.messages.*} for this module (UTF-8, no
     * fallback to the locale of the machine, see application.properties).
     *
     * @param basenames the base names of the bundles, in the order of {@code spring.messages.basename}
     */
    public static CliMessages of(List<String> basenames) {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasenames(basenames.toArray(String[]::new));
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return new CliMessages(source);
    }

    public String get(String key, String... arguments) {
        return messageSource.getMessage(key, arguments, LocaleContextHolder.getLocale());
    }
}
