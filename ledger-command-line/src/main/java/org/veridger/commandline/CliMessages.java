// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.List;
import java.util.Locale;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.veridger.domain.error.ErrorPhrase;

/** Every user-visible text comes from the one MessageSource. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class CliMessages {

    /** The texts of the words that the product puts into an argument ({@link ErrorPhrase}). */
    private static final MessageSource PHRASES = of(List.of("messages/ledger-subjects")).messageSource;

    private final MessageSource messageSource;
    /** The language of the texts; none for the one of the process and its thread. */
    private final @Nullable Locale language;

    /** The same messages in the language of another process. */
    public CliMessages in(Locale other) {
        return new CliMessages(messageSource, other);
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
        return new CliMessages(source, null);
    }

    public String get(String key, String... arguments) {
        return messageSource.getMessage(key, arguments, locale());
    }

    private Locale locale() {
        return language == null ? LocaleContextHolder.getLocale() : language;
    }

    /**
     * An argument of the text of the refusal {@code code} as the reader gets it: the words of the product in the language of
     * the texts, any other value as it is.
     */
    public String argument(String code, String argument) {
        return ErrorPhrase.match(code, argument)
                .map(phrase -> PHRASES.getMessage(phrase.messageKey(), phrase.arguments().toArray(), locale()))
                .orElse(argument);
    }
}
