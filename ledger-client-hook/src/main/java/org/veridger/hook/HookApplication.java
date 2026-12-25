// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.imperative.ImperativeHttpClientAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.reactive.ReactiveHttpClientAutoConfiguration;

/**
 * The client of Veridger on the PC as a Spring Boot application: the resident program. It answers on the loopback only and keeps
 * running between the calls. The host starts the light client ({@code java -jar ledger-client-hook.jar <client>}), and the client
 * asks this application.
 *
 * <p>The settings of Spring Boot for every HTTP client ({@code spring.http.clients}) are left out: the program has its own, which
 * send the token of the server and the files of the agents, and the environment of a project must not change where or how they do that.
 */
@SpringBootApplication(proxyBeanMethods = false,
        exclude = {HttpClientAutoConfiguration.class, ImperativeHttpClientAutoConfiguration.class,
                ReactiveHttpClientAutoConfiguration.class})
@ConfigurationPropertiesScan
public class HookApplication {}
