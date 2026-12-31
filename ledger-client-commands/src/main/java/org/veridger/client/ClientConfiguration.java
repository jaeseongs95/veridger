// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import org.veridger.testformat.XmlCaseMerger;
import org.springframework.context.annotation.Bean;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.veridger.client.attachment.TransferClientConfiguration;
import org.veridger.commandline.OwnCallConfiguration;

/**
 * The commands of the client side and their messages; what they take from the process is in {@link ClientProcessConfiguration}, which
 * the scan finds.
 */
@Configuration(proxyBeanMethods = false)
@ComponentScan(basePackages = { "org.veridger.commandline", "org.veridger.client" },
        // the calls come from other processes; the transfers of a command use the one HTTP client of the process
        excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
                classes = { OwnCallConfiguration.class, TransferClientConfiguration.class }))
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class ClientConfiguration {

    /** A new merger for each upload or file: it accumulates what it reads. */
    @Bean
    Supplier<XmlCaseMerger> xmlCaseMergers() {
        return XmlCaseMerger::new;
    }
}
