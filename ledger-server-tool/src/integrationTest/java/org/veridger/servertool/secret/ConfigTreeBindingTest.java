// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.SystemProcessUser;
import org.veridger.commandline.testing.RequiresPosixPermissions;
import org.veridger.files.PinnedDirectory;

/** Test-only stand-in for the server-side configuration records that will consume the secret directory. */
@VeridgerKind("INT")
class ConfigTreeBindingTest {

    @ConfigurationProperties("ledger.mcp")
    record McpSecrets(String bearerToken, String dbPassword) {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(McpSecrets.class)
    static class BindingConfiguration {
    }

    @TempDir
    Path tmp;

    private static ConfigurableApplicationContext start(Path secrets) {
        return new SpringApplicationBuilder(BindingConfiguration.class)
                .web(WebApplicationType.NONE)
                .properties(configImport(secrets))
                .run();
    }

    /** The secret store works on POSIX file systems only, so the path is used as the configtree location as it is. */
    private static String configImport(Path secrets) {
        return "spring.config.import=configtree:" + secrets + "/";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9301")
    @Test
    @RequiresPosixPermissions
    @DisplayName("SEC-007 files written by the secret store are bound by configtree into a ConfigurationProperties record")
    void sec007_configtreeRoundTrip() {
        Path secrets = tmp.resolve("secrets");
        SecretStore store = new SecretStore(secrets, secrets.getParent(), new SystemProcessUser());
        store.store(new SecretName("ledger.mcp.bearer-token"), "bearer-é-VALUE-1".toCharArray());
        store.store(new SecretName("ledger.mcp.db-password"), "db-VALUE-2".toCharArray());

        try (ConfigurableApplicationContext context = start(secrets)) {
            McpSecrets bound = context.getBean(McpSecrets.class);

            assertThat(bound.bearerToken()).isEqualTo("bearer-é-VALUE-1");
            assertThat(bound.dbPassword()).isEqualTo("db-VALUE-2");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9303")
    @Test
    @RequiresPosixPermissions
    @DisplayName("SEC-015 a temporary file left behind by a crash is not visible to configtree as a property")
    void sec015_leftoverTemporaryFileIsNotAProperty() throws IOException {
        Path secrets = tmp.resolve("secrets");
        new SecretStore(secrets, secrets.getParent(), new SystemProcessUser())
                .store(new SecretName("ledger.mcp.bearer-token"), "bearer-VALUE-1".toCharArray());
        String leftover = PinnedDirectory.newTemporaryName();
        Files.writeString(secrets.resolve(leftover), "partial-VALUE-9");

        List<String> names = propertyNamesSeenBy(secrets);

        assertThat(names).contains("ledger.mcp.bearer-token");
        assertThat(names).noneMatch(name -> name.contains(leftover));
    }

    private static List<String> propertyNamesSeenBy(Path secrets) {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(EmptyConfiguration.class)
                .web(WebApplicationType.NONE)
                .properties(configImport(secrets))
                .run()) {
            List<String> names = new ArrayList<>();
            for (PropertySource<?> source : context.getEnvironment().getPropertySources()) {
                if (source instanceof EnumerablePropertySource<?> enumerable) {
                    names.addAll(Arrays.asList(enumerable.getPropertyNames()));
                }
            }
            return names;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class EmptyConfiguration {
    }
}
