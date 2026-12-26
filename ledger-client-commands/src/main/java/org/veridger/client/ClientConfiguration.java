// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.veridger.commandline.OwnCallConfiguration;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.SystemProcessUser;

/** The commands of the client side, their messages, and the JSON of their files as Spring Boot reads and writes it by default. */
@Configuration(proxyBeanMethods = false)
@ComponentScan(basePackages = { "org.veridger.commandline", "org.veridger.client" },
        // the calls come from other processes
        excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = OwnCallConfiguration.class))
@ImportAutoConfiguration({ MessageSourceAutoConfiguration.class, JacksonAutoConfiguration.class })
class ClientConfiguration {

    /** The account of this process. */
    @Bean
    ProcessUser processUser() {
        return SystemProcessUser.create();
    }
}
