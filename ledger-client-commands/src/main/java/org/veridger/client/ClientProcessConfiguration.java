// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.net.http.HttpClient;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.veridger.commandline.CliClockConfiguration;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.SystemProcessUser;

/**
 * What the configurations of the commands take from the process: its account, its one HTTP client, its clock and the JSON mapper as
 * Spring Boot makes it by default. A configuration that uses one of them imports this one.
 */
@Configuration(proxyBeanMethods = false)
@Import(CliClockConfiguration.class)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
public class ClientProcessConfiguration {

    /** The account of this process. */
    @Bean
    ProcessUser processUser() {
        return SystemProcessUser.create();
    }

    /**
     * The one HTTP client of every request with the connections of this process; it ends with the program, which does not wait for
     * a request in flight.
     */
    @Bean(destroyMethod = "shutdownNow")
    HttpClient httpClient() {
        return HttpConnections.clientOfThisProcess();
    }
}
