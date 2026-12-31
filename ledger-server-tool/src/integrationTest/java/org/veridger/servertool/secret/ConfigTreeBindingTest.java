// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.veridger.files.ServiceRole;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.SystemProcessUser;
import org.veridger.commandline.testing.RequiresPosixPermissions;
import org.veridger.files.PinnedDirectory;

/** What the servers see of the secret folder, which they read with a {@code configtree:} import. */
@VeridgerKind("INT")
class ConfigTreeBindingTest {

    @TempDir
    Path tmp;

    /** The secret store works on POSIX file systems only, so the path is used as the configtree location as it is. */
    private static String configImport(Path secrets) {
        return "spring.config.import=configtree:" + secrets + "/";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9303")
    @Test
    @RequiresPosixPermissions
    @DisplayName("SEC-015 a temporary file left behind by a crash is not visible to configtree as a property")
    void sec015_leftoverTemporaryFileIsNotAProperty() throws IOException {
        Path secrets = tmp.resolve("secrets");
        new SecretStore(secrets, secrets.getParent(), SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN))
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
