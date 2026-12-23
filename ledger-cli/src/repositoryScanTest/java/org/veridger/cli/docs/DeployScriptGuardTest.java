// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Guards the six thin {@code deploy/} bootstrap scripts: forbids embedded scripting engines and internal tracking IDs,
 * enforces tight line-count bounds, verifies trust-boundary checks and Java handoff targets, and keeps
 * {@code .github/workflows/release-publish.yml} key-pinning and version-sync checks aligned.
 */
@VeridgerKind("UNIT")
class DeployScriptGuardTest {

    private static final List<String> ALL_SCRIPTS = List.of(
            "deploy/install.sh",
            "deploy/install.cmd",
            "deploy/veridger-updater.sh",
            "deploy/veridger-updater.cmd",
            "deploy/install-hook.sh",
            "deploy/install-hook.cmd");

    private static final Map<String, Integer> MAX_LINES = Map.of(
            "deploy/install.sh", 330,
            "deploy/install.cmd", 330,
            "deploy/veridger-updater.sh", 120,
            "deploy/veridger-updater.cmd", 200,
            "deploy/install-hook.sh", 295,
            "deploy/install-hook.cmd", 280);

    private static final List<Pattern> FORBIDDEN_ENGINES = List.of(
            Pattern.compile("powershell", Pattern.CASE_INSENSITIVE),
            Pattern.compile("pwsh", Pattern.CASE_INSENSITIVE),
            Pattern.compile("add-type", Pattern.CASE_INSENSITIVE),
            Pattern.compile("scriptblock", Pattern.CASE_INSENSITIVE),
            Pattern.compile("invoke-expression", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\biex\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("-encodedcommand", Pattern.CASE_INSENSITIVE),
            Pattern.compile("-executionpolicy", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bpython3?\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\beval\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("csc\\.exe", Pattern.CASE_INSENSITIVE));

    private static final List<Pattern> INTERNAL_IDS = List.of(
            Pattern.compile("PG_" + "LEDGER_MCP"),
            Pattern.compile("\\b[IDSTC]-[0-9]{4}\\b"),
            Pattern.compile("\\bWave [0-9]+\\b"),
            Pattern.compile("\\bSEC-[0-9]+\\b"));

    private static final Pattern SH_PINNED_KEY = Pattern.compile(
            "(?m)^RELEASE_SIGNING_KEY='(ssh-ed25519 [A-Za-z0-9+/=]+ veridger-release-signing)'$");
    private static final Pattern SH_VERSION = Pattern.compile("(?m)^VERSION=(v[0-9]+\\.[0-9]+\\.[0-9]+)$");
    private static final Pattern INSTALL_CMD_VERSION = Pattern.compile(
            "(?m)^if \"%VI_VER%\"==\"\" set \"VI_VER=(v[0-9]+\\.[0-9]+\\.[0-9]+)\"$");
    private static final Pattern HOOK_CMD_VERSION = Pattern.compile(
            "(?m)^set \"VH_VER=(v[0-9]+\\.[0-9]+\\.[0-9]+)\"");

    @ParameterizedTest
    @ValueSource(strings = {
        "deploy/install.sh",
        "deploy/install.cmd",
        "deploy/veridger-updater.sh",
        "deploy/veridger-updater.cmd",
        "deploy/install-hook.sh",
        "deploy/install-hook.cmd"
    })
    @DisplayName("thin deploy scripts contain zero embedded scripting engines or bypass flags")
    void scriptsForbidEmbeddedScriptingEngines(String script) {
        String text = Repository.read(script);
        for (Pattern pattern : FORBIDDEN_ENGINES) {
            assertThat(pattern.matcher(text).find())
                    .as("%s must not match forbidden pattern %s", script, pattern.pattern())
                    .isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "deploy/install.sh",
        "deploy/install.cmd",
        "deploy/veridger-updater.sh",
        "deploy/veridger-updater.cmd",
        "deploy/install-hook.sh",
        "deploy/install-hook.cmd"
    })
    @DisplayName("thin deploy scripts contain zero internal tracking IDs")
    void scriptsContainNoInternalTrackingIds(String script) {
        String text = Repository.read(script);
        for (Pattern pattern : INTERNAL_IDS) {
            assertThat(pattern.matcher(text).find())
                    .as("%s must not match internal ID pattern %s", script, pattern.pattern())
                    .isFalse();
        }
    }

    @Test
    @DisplayName("each thin deploy script stays within its tight line-count bound")
    void scriptsStayThin() {
        for (String script : ALL_SCRIPTS) {
            long lineCount = Repository.read(script).lines().count();
            int limit = MAX_LINES.get(script);
            assertThat(lineCount)
                    .as("%s line count", script)
                    .isLessThanOrEqualTo(limit);
        }
    }

    @Test
    @DisplayName("each thin deploy script invokes its target Java command and keeps trust-boundary checks")
    void scriptsInvokeTargetCommandsAndKeepTrustBoundaryChecks() {
        assertThat(commandLines("deploy/install.sh"))
                .contains("/ledger-cli.jar\" install ", "-Y verify ", "\"$RELEASE_SIGNING_KEY\" >",
                        "sha256sum <", "umask 077", "[ ! -L ");
        assertThat(commandLines("deploy/install.cmd"))
                .contains("\\ledger-cli.jar\" %VI_CMD_ARGS%", "-Y verify ", "%RELEASE_SIGNING_KEY%>",
                        "\"%VI_CERTUTIL%\" -hashfile ", "\"%VI_ICACLS%\" ", "%%~aI");

        // The updaters leave the signature to ledger-cli.jar: what they check themselves are the options and the paths.
        assertThat(commandLines("deploy/veridger-updater.sh"))
                .contains("/ledger-cli.jar\" host-update apply ", "umask 077", "[ ! -L ");
        assertThat(commandLines("deploy/veridger-updater.cmd"))
                .contains("\\ledger-cli.jar\" host-update apply ", "\"%VU_ICACLS%\" ", "%%~aI");

        assertThat(commandLines("deploy/install-hook.sh"))
                .contains("/ledger-hook-resident.jar\" ", "set -- install-hook ", "-Y verify ", "\"$RELEASE_SIGNING_KEY\" >",
                        "sha256sum <", "umask 077", "[ ! -L ");
        assertThat(commandLines("deploy/install-hook.cmd"))
                .contains("\\ledger-hook-resident.jar\" %VH_CMD_ARGS%", "-Y verify ", "%RELEASE_SIGNING_KEY%>",
                        "\"%VH_CERTUTIL%\" -hashfile ", "\"%VH_ICACLS%\" ", "%%~aI");
    }

    @ParameterizedTest
    @ValueSource(strings = {"deploy/install.cmd", "deploy/veridger-updater.cmd", "deploy/install-hook.cmd"})
    @DisplayName("no Windows script compares an exit code with \"errorlevel\", which takes a negative code for a success")
    void windowsScriptsTakeEveryOtherCodeForAFailure(String script) {
        assertThat(commandLines(script)).doesNotContainPattern("(?i)\\bif\\s+(?:not\\s+)?errorlevel\\b");
    }

    @Test
    @DisplayName("all six deploy scripts agree with release-publish.yml on pinned signing key and version markers")
    void scriptsMatchReleasePublishWorkflow() {
        String workflow = Repository.read(".github/workflows/release-publish.yml");
        assertThat(workflow)
                .contains("RELEASE_SIGNING_KEY='$pinned'")
                .contains("set \\\"RELEASE_SIGNING_KEY=$pinned\\\"")
                .contains("VERSION=$TAG")
                .contains("if \\\"%VI_VER%\\\"==\\\"\\\" set \\\"VI_VER=$TAG\\\"")
                .contains("set \\\"VH_VER=$TAG\\\"");

        Matcher keyMatcher = SH_PINNED_KEY.matcher(Repository.read("deploy/install.sh"));
        assertThat(keyMatcher.find()).as("pinned key in deploy/install.sh").isTrue();
        String pinned = keyMatcher.group(1);

        for (String shScript : List.of("deploy/install-hook.sh", "deploy/veridger-updater.sh")) {
            assertThat(Repository.read(shScript))
                    .as("pinned key in %s", shScript)
                    .contains("RELEASE_SIGNING_KEY='" + pinned + "'");
        }
        for (String cmdScript : List.of(
                "deploy/install.cmd", "deploy/install-hook.cmd", "deploy/veridger-updater.cmd")) {
            assertThat(Repository.read(cmdScript))
                    .as("pinned key in %s", cmdScript)
                    .contains("set \"RELEASE_SIGNING_KEY=" + pinned + "\"");
        }

        Matcher installShVer = SH_VERSION.matcher(Repository.read("deploy/install.sh"));
        Matcher hookShVer = SH_VERSION.matcher(Repository.read("deploy/install-hook.sh"));
        Matcher installCmdVer = INSTALL_CMD_VERSION.matcher(Repository.read("deploy/install.cmd"));
        Matcher hookCmdVer = HOOK_CMD_VERSION.matcher(Repository.read("deploy/install-hook.cmd"));
        assertThat(installShVer.find()).isTrue();
        assertThat(hookShVer.find()).isTrue();
        assertThat(installCmdVer.find()).isTrue();
        assertThat(hookCmdVer.find()).isTrue();
        String tag = installShVer.group(1);
        assertThat(hookShVer.group(1)).isEqualTo(tag);
        assertThat(installCmdVer.group(1)).isEqualTo(tag);
        assertThat(hookCmdVer.group(1)).isEqualTo(tag);
    }

    /** The text of a script without its comments: a check that only a comment names is not made. */
    private static String commandLines(String script) {
        return Repository.read(script).lines()
                .filter(line -> !line.startsWith("rem ") && !line.stripLeading().startsWith("#"))
                .collect(Collectors.joining("\n"));
    }
}
