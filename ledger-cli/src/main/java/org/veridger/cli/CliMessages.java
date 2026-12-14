// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

/** Every user-visible text comes from the one MessageSource. */
@Component
public class CliMessages {

    private final MessageSource messageSource;

    public CliMessages(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    public String get(String key, String... arguments) {
        return messageSource.getMessage(key, arguments, LocaleContextHolder.getLocale());
    }
}
