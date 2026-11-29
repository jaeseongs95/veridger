// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.domain.value.OwnerIdentity;

class InstalledVersionTest {

    @Test
    void installedBuildVersionWinsOverStaleDeploymentSetting() {
        context(false, null).run(application -> assertThat(application.getBean(UpdateService.class)
                .inspect().currentVersion()).isEqualTo("10.0.3"));
    }

    @Test
    void staleSettingCannotOfferOrInstallAnOlderRelease() throws Exception {
        var releases = mock(ReleaseClient.class);
        when(releases.fetchLatest()).thenReturn(new ReleaseInfo("v10.0.2", new SemVer(10, 0, 2),
                "https://example.test/release", List.of(), 25));
        context(true, releases).run(application -> {
            var service = application.getBean(UpdateService.class);
            assertThat(service.inspect().availability()).isEqualTo(UpdateService.Availability.UP_TO_DATE);
            assertThat(service.inspect().canApply()).isFalse();
            var result = service.applyLatest(OwnerIdentity.of("owner"));
            assertThat(result.accepted()).isFalse();
            assertThat(result.flashKey()).isEqualTo("updates.error.upToDate");
        });
    }

    private ApplicationContextRunner context(boolean enabled, ReleaseClient releases) {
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
                .withBean(LedgerAdminProperties.class, () -> properties)
                .withBean(BuildProperties.class, () -> new BuildProperties(build))
                .withBean(ReleaseClient.class, () -> releases == null ? mock(ReleaseClient.class) : releases)
                .withBean(ChecksumVerifier.class, () -> mock(ChecksumVerifier.class))
                .withBean(UpdateQueue.class, () -> queue)
                .withBean(Clock.class, Clock::systemUTC);
    }
}
