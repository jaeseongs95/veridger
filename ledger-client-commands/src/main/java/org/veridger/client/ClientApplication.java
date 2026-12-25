// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.SystemProcessUser;

/**
 * The commands of the client side ({@link ClientCommand}), one of which each run of the program carries out. It has no database and
 * reads no settings file of a server: what a command needs is on its command line, and the bearer token of {@code mcp-check} is in
 * the secret store of the installation.
 */
@SpringBootConfiguration
@ComponentScan({ "org.veridger.commandline", "org.veridger.client" })
@ImportAutoConfiguration({ MessageSourceAutoConfiguration.class, JacksonAutoConfiguration.class })
@ConfigurationPropertiesScan
public class ClientApplication {

    /** The base names of the messages of the client side ({@code spring.messages.basename}). */
    public static final List<String> BASENAMES = List.of("commandline-messages", "client-messages");

    /** Runs the command line and returns the exit code of the program. */
    public static int run(String[] args) {
        return SpringApplication.exit(application().run(args));
    }

    /** The application with the name of its settings file, client-tool.properties: every program has one of its own. */
    public static SpringApplication application() {
        SpringApplication application = new SpringApplication(ClientApplication.class);
        application.setDefaultProperties(Map.of("spring.config.name", "client-tool"));
        return application;
    }

    /** The account of this process. */
    @Bean
    ProcessUser processUser() {
        return new SystemProcessUser();
    }
}
