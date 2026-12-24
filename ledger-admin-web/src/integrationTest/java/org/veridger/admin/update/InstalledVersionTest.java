// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.SemVer;

@VeridgerKind("INT")
class InstalledVersionTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7957")
    @Test
    void installedBuildVersionWinsOverStaleDeploymentSetting() {
        context(false, null).run(application -> assertThat(application.getBean(UpdateService.class)
                .inspect().currentVersion()).isEqualTo("10.0.3"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7958")
    @Test
    void staleSettingCannotOfferOrInstallAnOlderRelease() throws Exception {
        var releases = mock(ReleaseClient.class);
        when(releases.fetchLatest()).thenReturn(new ReleaseInfo("v10.0.2", new SemVer(10, 0, 2),
                "https://example.test/release", List.of()));
        context(true, releases).run(application -> {
            var service = application.getBean(UpdateService.class);
            assertThat(service.inspect().availability()).isEqualTo(UpdateService.Availability.UP_TO_DATE);
            assertThat(service.inspect().canApply()).isFalse();
            var result = service.applyLatest(OwnerIdentity.of("owner"));
            assertThat(result.accepted()).isFalse();
            assertThat(result.flashKey()).isEqualTo("updates.error.upToDate");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9791")
    @Test
    void releaseNeedsAMigrationOnlyWhenItsSignedManifestRequiresMoreThanTheInstalledSchema() throws Exception {
        URI base = URI.create("https://example.test/dl/");
        List<ReleaseAsset> assets = java.util.stream.Stream.of("SHA256SUMS", "SHA256SUMS.sig", "ledger-cli.jar",
                "ledger-mcp-server.jar", "ledger-admin-web.jar").map(name -> new ReleaseAsset(name, base.resolve(name), 1)).toList();
        for (int required : new int[] {24, 25, 26}) {
            var releases = mock(ReleaseClient.class);
            when(releases.fetchLatest()).thenReturn(new ReleaseInfo("v10.0.4", new SemVer(10, 0, 4),
                    "https://example.test/release", assets));
            when(releases.downloadBytes(any(), anyLong())).thenReturn(new byte[0]);
            var verifier = mock(ChecksumVerifier.class);
            when(verifier.requiredSchema(any())).thenReturn(required);
            context(true, releases, verifier).run(application -> {
                var service = application.getBean(UpdateService.class);
                // the page knows the release by its version only: the schema it needs is signed and read when it is applied
                assertThat(service.inspect().currentSchemaVersion()).isEqualTo(25);
                assertThat(service.inspect().availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);
                // a release that needs no newer schema passes the schema check and stops at the empty manifest of the mock
                assertThat(service.applyLatest(OwnerIdentity.of("owner")).flashKey()).isEqualTo(required > 25
                        ? "updates.error.schemaRequired"
                        : "updates.error.manifestInvalid");
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7959")
    @Test
    void disabledAndFailedChecksStillShowTheInstalledSchema() throws Exception {
        context(false, null).run(application -> {
            var view = application.getBean(UpdateService.class).inspect();
            assertThat(view.availability()).isEqualTo(UpdateService.Availability.DISABLED);
            assertThat(view.currentSchemaVersion()).isEqualTo(25);
        });
        var releases = mock(ReleaseClient.class);
        when(releases.fetchLatest()).thenThrow(new java.io.IOException("offline"));
        context(true, releases).run(application -> {
            var view = application.getBean(UpdateService.class).inspect();
            assertThat(view.availability()).isEqualTo(UpdateService.Availability.CHECK_FAILED);
            assertThat(view.currentSchemaVersion()).isEqualTo(25);
        });
    }

    private ApplicationContextRunner context(boolean enabled, @Nullable ReleaseClient releases) {
        return context(enabled, releases, mock(ChecksumVerifier.class));
    }

    private ApplicationContextRunner context(boolean enabled, @Nullable ReleaseClient releases, ChecksumVerifier verifier) {
        var properties = mock(LedgerAdminProperties.class);
        var update = mock(LedgerAdminProperties.Update.class);
        when(properties.update()).thenReturn(update);
        when(update.currentVersion()).thenReturn("10.0.0");
        when(update.enabled()).thenReturn(enabled);
        var queue = mock(UpdateQueue.class);
        when(queue.readStatus()).thenReturn(UpdateStatus.idle());
        var build = new Properties();
        build.setProperty("version", "10.0.3");
        return new ApplicationContextRunner()
                .withUserConfiguration(UpdateService.class)
                // the task executor of Spring that the service runs its staging on: in the application a virtual thread per task
                .withBean("applicationTaskExecutor", Executor.class, InstalledVersionTest::virtualThreadExecutor)
                .withBean(LedgerAdminProperties.class, () -> properties)
                .withBean(SchemaVersionSource.class, () -> () -> 25)
                .withBean(BuildProperties.class, () -> new BuildProperties(build))
                .withBean(ReleaseClient.class, () -> releases == null ? mock(ReleaseClient.class) : releases)
                .withBean(ChecksumVerifier.class, () -> verifier)
                .withBean(UpdateQueue.class, () -> queue)
                .withBean(Clock.class, Clock::systemUTC);
    }

    private static Executor virtualThreadExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("update-");
        executor.setVirtualThreads(true);
        return executor;
    }
}
