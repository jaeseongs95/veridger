// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.release.ReleaseOptionVectors;

@VeridgerKind("UNIT")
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
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_REPOSITORIES")
    @DisplayName("malformed repositories are rejected")
    void rejectsInvalidRepositories(String repo) {
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, 8865, repo, Duration.ofSeconds(60), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid repository");
    }

    @Test
    @DisplayName("every repository form that a release can come from is accepted")
    void acceptsValidRepositories() {
        assertThat(ReleaseOptionVectors.VALID_REPOSITORIES).allSatisfy(repo -> assertThat(new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, 8865, repo, Duration.ofSeconds(60), null).repository()).isEqualTo(repo));
    }

    @Test
    @DisplayName("health ceilings that are not positive or longer than an int of seconds are rejected")
    void rejectsNonPositiveHealthCeiling() {
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, 8865, "owner/repo", Duration.ZERO, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, 8865, "owner/repo", Duration.ofSeconds(-5), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostUpdateApplyOptions(
                "veridger", LIB, ETC, 8765, 8865, "owner/repo", Duration.ofSeconds(1L << 31), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("between 1 and 2147483647");
    }

    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_HEALTH_CEILINGS")
    @DisplayName("the command refuses a health ceiling that is no whole number of seconds in range as a wrong command line")
    void theCommandRefusesInvalidHealthCeilings(String ceiling) {
        assertApplyRefuses("veridger", "8765", "8865", "owner/repo", ceiling);
    }

    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_PORTS")
    @DisplayName("the command refuses a port that the updater scripts refuse as a wrong command line")
    void theCommandRefusesInvalidPorts(String port) {
        assertApplyRefuses("veridger", port, "8865", "owner/repo", "60");
        assertApplyRefuses("veridger", "8765", port, "owner/repo", "60");
    }

    @Test
    @DisplayName("the command refuses an instance name and a repository of another form as a wrong command line")
    void theCommandRefusesInvalidNames() {
        assertApplyRefuses("app-admin", "8765", "8865", "owner/repo", "60");
        assertApplyRefuses("veridger", "8765", "8865", "owner/..", "60");
    }

    private static void assertApplyRefuses(String name, String mcpPort, String adminPort, String repo, String ceiling) {
        HostUpdateCommand command = new HostUpdateCommand(new RecordingOutput());
        DefaultApplicationArguments arguments = new DefaultApplicationArguments("--name=" + name, "--lib=lib", "--etc=etc",
                "--mcp-port=" + mcpPort, "--admin-port=" + adminPort, "--repo=" + repo, "--health-ceiling=" + ceiling);

        assertThatThrownBy(() -> command.run(List.of("apply"), arguments)).isInstanceOfSatisfying(UsageException.class,
                refused -> assertThat(refused.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
    }
}
