// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ProcessUser;
import org.veridger.servertool.deploy.DeployLayout.Platform;

/**
 * CLI-PRN-05 (plan 2.3): every {@code Platform} has exactly one {@code ServicePlatform} component, chosen by the enum in one
 * place ({@code ServicePlatforms}); a context that lacks one, or has two for one platform, does not start and names the
 * platform. The context is made with an {@code ApplicationContextRunner} over the real components.
 */
@VeridgerKind("INT")
class ServicePlatformTest {

    /** A platform that does nothing: what a context has when somebody adds a second component for a platform. */
    private static final class SecondLinux implements ServicePlatform {

        @Override
        public Platform platform() {
            return Platform.LINUX;
        }

        @Override
        public Path hostPath(@Nullable Path root, String path) {
            return root == null ? Path.of(path) : root.resolve(path);
        }

        @Override
        public DeployLayout layout(String name, @Nullable String home) {
            return DeployLayout.linux(name);
        }

        @Override
        public List<RenderedFile> serviceDefinitions(DeployParameters parameters) {
            return List.of();
        }

        @Override
        public List<String> refusedOptions(DeployParameters parameters) {
            return List.of();
        }

        @Override
        public void prepare(DeployLayout layout, @Nullable Path root, Path jars, Path driver, List<Path> wrappers) {
        }
    }

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withBean(ProcessUser.class, () -> _ -> () -> "tester")
                .withUserConfiguration(ServicePlatforms.class, DeployRenderer.class, DeployFiles.class, HostFiles.class,
                        WindowsAccess.class, SystemHostAccounts.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9205")
    @Test
    @DisplayName("CLI-PRN-05 with both platform components the context starts and every Platform finds its own, by the enum in one place; --platform names each by its option")
    void everyPlatformHasItsComponent() {
        runner().withUserConfiguration(LinuxPlatform.class, WindowsPlatform.class).run(context -> {
            assertThat(context).hasNotFailed();
            ServicePlatforms platforms = context.getBean(ServicePlatforms.class);
            for (Platform platform : Platform.values()) {
                assertThat(platforms.of(platform).platform()).isEqualTo(platform);
                assertThat(platforms.named(platform.option())).contains(platform);
            }
            assertThat(platforms.of(Platform.LINUX)).isInstanceOf(LinuxPlatform.class);
            assertThat(platforms.of(Platform.WINDOWS)).isInstanceOf(WindowsPlatform.class);
            assertThat(platforms.named("Linux")).as("the option is matched exactly").isEmpty();
            assertThat(platforms.named("macos")).isEmpty();
            assertThat(context.getBean(DeployRenderer.class)).isNotNull();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9206")
    @Test
    @DisplayName("CLI-PRN-05 a platform without a component stops the start and names the platform")
    void aMissingPlatformStopsTheStart() {
        runner().withUserConfiguration(LinuxPlatform.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class)
                    .rootCause().hasMessage("No ServicePlatform for WINDOWS");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9207")
    @Test
    @DisplayName("CLI-PRN-05 two components for one platform stop the start and name the platform")
    void aDoublePlatformStopsTheStart() {
        runner().withUserConfiguration(LinuxPlatform.class, WindowsPlatform.class)
                .withBean("secondLinux", ServicePlatform.class, SecondLinux::new).run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().isInstanceOf(IllegalStateException.class)
                            .hasMessage("More than one ServicePlatform for LINUX");
                });
    }
}
