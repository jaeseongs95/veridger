// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * The client of Veridger on the PC as a Spring Boot application: the resident program. It answers on the loopback only and keeps
 * running between the calls. The host starts the light client ({@code java -jar ledger-client-hook.jar <client>}), and the client
 * asks this application.
 */
@SpringBootApplication(proxyBeanMethods = false)
@ConfigurationPropertiesScan
public class HookApplication {}
