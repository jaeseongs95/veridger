// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostUpdateApplyOptionsTest {

    private static final Path LIB = Path.of("lib");
    private static final Path ETC = Path.of("etc");

    @Test
    @DisplayName("valid options derive mcp and admin service names cleanly")
    void validOptionsDeriveServiceNames() {
        HostUpdateApplyOptions options = new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, 8865, "jaeseongs95/veridger",
                HostUpdateApplyOptions.DEFAULT_HEALTH_CEILING, null);

        assertThat(options.mcpServiceName()).isEqualTo("veridger");
        assertThat(options.adminServiceName()).isEqualTo("veridger-admin");
        assertThat(options.healthCeiling()).isEqualTo(Duration.ofSeconds(600));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Veridger", "1app", "app-", "app-admin", "bad_name", "a01234567890123456789012"})
    @DisplayName("invalid instance names are rejected")
    void rejectsInvalidInstanceNames(String name) {
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                name, LIB, ETC, 8765, 8865, "owner/repo", Duration.ofSeconds(60), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 65536})
    @DisplayName("out-of-range ports are rejected")
    void rejectsInvalidPorts(int port) {
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                "veridger", LIB, ETC, port, 8865, "owner/repo", Duration.ofSeconds(60), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, port, "owner/repo", Duration.ofSeconds(60), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "noslash", "a/b/c", "owner/repo name", "https://github.com/a/b"})
    @DisplayName("malformed repositories are rejected")
    void rejectsInvalidRepositories(String repo) {
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, 8865, repo, Duration.ofSeconds(60), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("zero and negative health ceilings are rejected")
    void rejectsNonPositiveHealthCeiling() {
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, 8865, "owner/repo", Duration.ZERO, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, 8865, "owner/repo", Duration.ofSeconds(-5), null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
