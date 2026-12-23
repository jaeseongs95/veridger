// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * Explains why a program does not start on a PostgreSQL server that is too old (DATABASE_VERSION_TOO_OLD): the version of
 * the server, the one that is needed and what to do, instead of a stack trace. The servers and the command line tool all make
 * their pool in this module ({@link DriverDataSources}), so this one analyzer serves them all. The text comes from the message
 * bundle of the error codes.
 */
public class DatabaseVersionFailureAnalyzer extends AbstractFailureAnalyzer<InfrastructureException> {

    @Override
    protected @Nullable FailureAnalysis analyze(Throwable rootFailure, InfrastructureException cause) {
        if (cause.code() != InfrastructureCode.DATABASE_VERSION_TOO_OLD) {
            return null;
        }
        // made with new: Spring Boot creates a failure analyzer from spring.factories (reflection, no-argument constructor)
        // while the application context failed to start, so no container exists to inject a MessageSource from
        ResourceBundleMessageSource bundles = new ResourceBundleMessageSource();
        bundles.setBasename("messages/ledger-errors");
        bundles.setDefaultEncoding("UTF-8");
        bundles.setFallbackToSystemLocale(false);
        return new FailureAnalysis(cause.code().token() + ": " + bundles.getMessage(cause.code().messageKey(),
                cause.args().toArray(), LocaleContextHolder.getLocale()), null, cause);
    }
}
