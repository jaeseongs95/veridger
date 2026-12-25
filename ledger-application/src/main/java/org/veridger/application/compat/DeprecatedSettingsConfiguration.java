// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.compat;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.veridger.domain.rule.Deprecations;

/** Gives the log of the deprecated settings the deprecations of this release. */
@Configuration(proxyBeanMethods = false)
public class DeprecatedSettingsConfiguration {

    @Bean
    DeprecatedSettings deprecatedSettings(Environment environment) {
        return new DeprecatedSettings(environment, Deprecations.PRODUCT);
    }
}
