// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * How the pages write values that the API writes otherwise. The module is a bean that is no default candidate: only an injection
 * that names it gets it, so Boot does not add it to the {@code JsonMapper} of the API, which collects the modules of the
 * context.
 */
@Configuration(proxyBeanMethods = false)
class PageValuesConfiguration {

    static final String PERMISSION_VALUES = "permissionValues";

    /** A {@code @Bean} method because only here can a bean be declared as no default candidate. */
    @Bean(name = PERMISSION_VALUES, defaultCandidate = false)
    PermissionValues permissionValues() {
        return new PermissionValues();
    }
}
