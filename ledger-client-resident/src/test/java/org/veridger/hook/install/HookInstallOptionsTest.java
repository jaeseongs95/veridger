// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ProductVersion;
import org.veridger.hook.Client;

@VeridgerKind("UNIT")
class HookInstallOptionsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6926")
    @Test
    @DisplayName("parses defaults and installs local tag when --jars is supplied without --version")
    void defaultsAndLocalTag() {
        HookInstallOptions options = HookInstallOptions.parse(List.of("--jars=/opt/jars"));
        assertThat(options.help()).isFalse();
        assertThat(options.version()).isEqualTo("v" + ProductVersion.current().text());
        assertThat(options.versionGiven()).isFalse();
        assertThat(options.installTag()).isEqualTo("local");
        assertThat(options.repo()).isEqualTo(HookInstallOptions.DEFAULT_REPO);
        assertThat(options.jarsDir()).isEqualTo(Path.of("/opt/jars").normalize());
        assertThat(options.hosts()).containsExactly(Client.CODEX, Client.CLAUDE, Client.ANTIGRAVITY);
        assertThat(options.autostart()).isTrue();
        assertThat(options.installCli()).isTrue();
        assertThat(options.smoke()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6927")
    @Test
    @DisplayName("resolves install tags from --version and --release-tag")
    void resolvesVersionTags() {
        HookInstallOptions explicit = HookInstallOptions.parse(List.of("--version=v18.2.3"));
        assertThat(explicit.installTag()).isEqualTo("18.2.3");

        HookInstallOptions twoArg = HookInstallOptions.parse(List.of("--version", "v19.0.1"));
        assertThat(twoArg.installTag()).isEqualTo("19.0.1");

        HookInstallOptions latestWithoutTag = HookInstallOptions.parse(List.of("--version=latest"));
        assertThat(latestWithoutTag.installTag()).isEqualTo("local");

        HookInstallOptions latestWithTag = HookInstallOptions.parse(
                List.of("--version=latest", "--release-tag=v18.4.0"));
        assertThat(latestWithTag.installTag()).isEqualTo("18.4.0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6928")
    @Test
    @DisplayName("supports inline, multi-arg, and case-insensitive options and maps gemini to antigravity")
    void parsesAllOptionForms() {
        HookInstallOptions options = HookInstallOptions.parse(List.of(
                "--HOSTS", "codex", "gemini", "antigravity",
                "--JARS", "/tmp/jars",
                "--java=/usr/bin/java",
                "--data-dir", "/tmp/data",
                "--home-dir=/tmp/home",
                "--config-dir", "/tmp/config",
                "--cli-bin=/tmp/bin",
                "--repo", "owner/repo",
                "--NO-AUTOSTART",
                "--no-cli",
                "--no-smoke"));

        assertThat(options.hosts()).containsExactly(Client.CODEX, Client.ANTIGRAVITY);
        assertThat(options.jarsDir()).isEqualTo(Path.of("/tmp/jars").normalize());
        assertThat(options.javaExecutable()).isEqualTo(Path.of("/usr/bin/java").normalize());
        assertThat(options.dataDir()).isEqualTo(Path.of("/tmp/data").normalize());
        assertThat(options.homeDir()).isEqualTo(Path.of("/tmp/home").normalize());
        assertThat(options.configDir()).isEqualTo(Path.of("/tmp/config").normalize());
        assertThat(options.cliBin()).isEqualTo(Path.of("/tmp/bin").normalize());
        assertThat(options.repo()).isEqualTo("owner/repo");
        assertThat(options.autostart()).isFalse();
        assertThat(options.installCli()).isFalse();
        assertThat(options.smoke()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6929")
    @Test
    @DisplayName("recognizes -h and --help without validating other arguments")
    void helpOption() {
        assertThat(HookInstallOptions.parse(List.of("-h")).help()).isTrue();
        assertThat(HookInstallOptions.parse(List.of("--help")).help()).isTrue();
        assertThat(HookInstallOptions.parse(List.of("--repo=no repository", "--help", "--unknown")).help()).isTrue();
        assertThat(HookInstallOptions.parse(List.of("--unknown", "-h", "--repo=no repository")).help()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6930")
    @Test
    @DisplayName("rejects unknown options, missing values, invalid versions, hosts, and repos")
    void rejectsInvalidFlags() {
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--bogus")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("unknown option");
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--jars")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("missing value");
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--jars=")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("missing value");
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--hosts")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("missing value");
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--hosts= , ")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("at least one host");
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--hosts=unknown")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("unknown host");
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--version=18.0.0")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("invalid --version");
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--release-tag=latest")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("invalid --release-tag");
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--repo=bad")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("invalid --repo");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6931")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_REPOSITORIES")
    @DisplayName("refuses every repository that the other entry points refuse")
    void refusesInvalidRepositories(String repository) {
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--repo=" + repository)))
                .isInstanceOf(HookInstallException.class).hasMessageContaining("invalid --repo");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6932")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#VALID_REPOSITORIES")
    @DisplayName("accepts every repository that the other entry points accept")
    void acceptsValidRepositories(String repository) {
        assertThat(HookInstallOptions.parse(List.of("--repo=" + repository)).repo()).isEqualTo(repository);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6933")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_TAGS")
    @DisplayName("refuses every release tag that the other entry points refuse, as a version and as a release tag")
    void refusesInvalidTags(String tag) {
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--version=" + tag)))
                .isInstanceOf(HookInstallException.class).hasMessageContaining("invalid --version");
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--release-tag=" + tag)))
                .isInstanceOf(HookInstallException.class).hasMessageContaining("invalid --release-tag");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6934")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_PATHS")
    @DisplayName("refuses every path that the other entry points refuse")
    void refusesInvalidPaths(String path) {
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--jars=" + path)))
                .isInstanceOf(HookInstallException.class).hasMessageContaining("invalid path for --jars");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6935")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#VALID_TAGS")
    @DisplayName("accepts every release tag that the other entry points accept")
    void acceptsValidTags(String tag) {
        assertThat(HookInstallOptions.parse(List.of("--version=" + tag)).installTag()).isEqualTo(tag.substring(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6936")
    @ParameterizedTest
    @ValueSource(strings = {"--version", "--release-tag", "--repo", "--jars", "--java", "--data-dir", "--home-dir", "--config-dir",
            "--cli-bin", "--hosts"})
    @DisplayName("takes no following option for the value of an option")
    void takesNoOptionAsValue(String option) {
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of(option, "--no-cli")))
                .isInstanceOf(HookInstallException.class).hasMessageContaining("missing value for option: " + option);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6937")
    @Test
    @DisplayName("rejects the path of an alternate data stream (dir/file.txt:stream)")
    void rejectsAStreamPath() {
        assertThatThrownBy(() -> HookInstallOptions.parse(List.of("--jars=dir/file.txt:stream")))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("invalid path for --jars");
    }
}
