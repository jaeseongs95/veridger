// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import org.veridger.hook.keys.HostKeyStore;
import org.veridger.hook.keys.KeyStoreProperties;
import org.veridger.hook.resident.HookService;
import org.veridger.hook.resident.ResidentAccountProperties;
import org.veridger.hook.resident.ResidentRunner;
import org.veridger.hook.resident.ResidentServer;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;

/**
 * The client hook as a Spring Boot application without a web server: the resident program of the hook. The host starts
 * the light client ({@code java -jar ledger-client-hook.jar <client>}), and the client asks this application, which keeps
 * running between calls. The code of the client uses the module {@code java.base} of the JDK, ledger-files and, on Windows to
 * start this program, JNA. This application imports only the auto-configurations and beans the hook actually uses, scanning
 * only {@code *Dialect.class} adapters so that startup avoids full package and configuration-properties bytecode walks.
 */
@SpringBootConfiguration(proxyBeanMethods = false)
@ComponentScan(
        basePackageClasses = HookApplication.class,
        useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = HostDialect.class),
        resourcePattern = "*Dialect.class")
@Import({
    ResidentRunner.class,
    ResidentServer.class,
    HookService.class,
    HookCli.class,
    HookExitCode.class,
    HookClockConfiguration.class,
    HookMessagesConfiguration.class,
    HostDialects.class,
    JsonCodec.class,
    LedgerHook.class,
    HostKeyStore.class
})
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@EnableConfigurationProperties({KeyStoreProperties.class, ResidentAccountProperties.class})
public class HookApplication {}
